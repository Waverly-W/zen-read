// A small in-memory WebDAV server for the M1 tests: one independent folder per test under
// /library/<name>/, with real writes and faults the test switches on. Loopback only; the
// accounts are fictional. Tests control it from Node through /__library/<name>.
const APP = 'http://localhost:4173';
const folders = new Map();
const PASSWORD = 'fixture-only-password';
const folder = name => { if (!folders.has(name)) folders.set(name, { files: new Map(), log: [], faults: [], pageSize: 0, cors: true }); return folders.get(name); };
const body = request => new Promise((resolve, reject) => { const chunks = []; request.on('data', chunk => chunks.push(chunk)); request.on('end', () => resolve(Buffer.concat(chunks))); request.on('error', reject); });
const xml = value => value.replace(/[&<>]/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' })[char]);

export async function handleLibrary(request, response, url) {
  const control = /^\/__library\/([\w-]+)$/.exec(url.pathname);
  if (control) {
    if (request.headers.origin) { response.writeHead(403).end(); return true; }
    const state = folder(control[1]);
    if (request.method === 'POST') {
      const change = JSON.parse((await body(request)).toString('utf8'));
      for (const [name, content] of Object.entries(change.files ?? {})) if (content === null) state.files.delete(name); else state.files.set(name, Buffer.from(content, 'base64'));
      for (const key of ['faults', 'pageSize', 'cors']) if (key in change) state[key] = change[key];
      if (change.clearLog) state.log = [];
    }
    response.writeHead(200, { 'Content-Type': 'application/json' });
    response.end(JSON.stringify({ log: state.log, files: Object.fromEntries([...state.files].map(([name, bytes]) => [name, bytes.toString('base64')])) }));
    return true;
  }
  const match = /^\/library\/([\w-]+)\/(.*)$/.exec(url.pathname);
  if (!match) return false;
  const state = folder(match[1]), root = `/library/${match[1]}/`, method = request.method;
  const name = decodeURIComponent(match[2]).replace(/\/$/, '');
  const headers = state.cors ? {
    'Access-Control-Allow-Origin': APP, 'Access-Control-Allow-Methods': 'GET, PUT, MOVE, PROPFIND, OPTIONS',
    'Access-Control-Allow-Headers': 'Authorization, Content-Type, Depth, Destination, Overwrite', 'Access-Control-Expose-Headers': 'Link, Retry-After, WWW-Authenticate',
  } : {};
  const send = (status, content = '', extra = {}) => { state.log.push(`${method} ${name} ${status}`); response.writeHead(status, { ...headers, ...extra }); response.end(content); };
  const content = await body(request);
  if (method === 'OPTIONS') { response.writeHead(204, headers).end(); return true; }
  const user = Buffer.from((request.headers.authorization ?? '').replace(/^Basic /, ''), 'base64').toString('utf8');
  if (!/^(?:reader|other):/.test(user) || user.slice(user.indexOf(':') + 1) !== PASSWORD || request.headers.cookie) { send(401, '', { 'WWW-Authenticate': 'Basic realm="fixture"' }); return true; }
  const fault = state.faults.find(item => (item.method ?? method) === method && name.includes(item.path ?? '') && (item.times ?? 1) > 0);
  if (fault) {
    fault.times = (fault.times ?? 1) - 1;
    if (fault.delay) await new Promise(resolve => setTimeout(resolve, fault.delay));
    if (fault.drop === 'before') { state.log.push(`${method} ${name} dropped`); request.socket.destroy(); return true; }
    if (fault.status) { send(fault.status, '', fault.headers); return true; }
  }
  const children = prefix => { const found = new Map(); for (const file of state.files.keys()) if (file.startsWith(prefix)) { const [first, ...rest] = file.slice(prefix.length).split('/'); found.set(first, rest.length > 0); } return [...found]; };
  const done = (status, ...rest) => { if (fault?.drop === 'after') { state.log.push(`${method} ${name} done-then-dropped`); request.socket.destroy(); } else send(status, ...rest); };
  if (method === 'GET') { const bytes = state.files.get(name); done(bytes ? 200 : 404, bytes); }
  else if (method === 'PUT') { state.files.set(name, content); done(201); }
  else if (method === 'MOVE') {
    const target = decodeURIComponent(new URL(request.headers.destination).pathname.slice(root.length)), bytes = state.files.get(name);
    if (!bytes) done(404); else { state.files.delete(name); state.files.set(target, bytes); done(201); }
  } else if (method === 'PROPFIND') {
    const all = children(`${name}/`);
    if (!all.length) { done(404); return true; }
    const page = Number(url.searchParams.get('page') ?? 0), size = state.pageSize || all.length, part = all.slice(page * size, (page + 1) * size);
    const row = (href, directory) => `<d:response><d:href>${xml(encodeURI(href))}</d:href><d:propstat><d:prop><d:resourcetype>${directory ? '<d:collection/>' : ''}</d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>`;
    done(207, `<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">${row(`${root}${name}/`, true)}${part.map(([child, directory]) => row(`${root}${name}/${child}`, directory)).join('')}</d:multistatus>`,
      { 'Content-Type': 'application/xml; charset=utf-8', ...((page + 1) * size < all.length ? { Link: `<${root}${name}/?page=${page + 1}>; rel="next"` } : {}) });
  } else done(405);
  return true;
}
