import { parsePortMessage, parseWindowHandshake, type Command, type Context, type EventMessage, type ReaderBridge, type Reply, type Request } from './protocol';
import { isExpectedWindowEvent, parsePublicOrigins } from '../security/origins';
import { LIMITS } from '../security/limits';

export type ReaderState = 'idle' | 'frameLoading' | 'handshaking' | 'opening' | 'restoring' | 'ready' | 'closing' | 'closed' | 'failed';
export type ReaderBuild = { protocol: 1; buildId: string; appOrigin: string; readerOrigin: string };
type Timer = number;
export type ReaderClock = { setTimeout(callback: () => void, milliseconds: number): Timer; clearTimeout(timer: Timer): void };
export type ReaderControllerOptions = {
  iframe: HTMLIFrameElement;
  build: ReaderBuild;
  beforeClose?: () => Promise<void>;
  window?: Window;
  messageChannelFactory?: () => MessageChannel;
  clock?: ReaderClock;
  uuid?: () => string;
};
type Flight = {
  request: Request;
  resolve: (reply: Reply) => void;
  reject: (error: Error) => void;
  timer?: Timer;
  unlisten?: () => void;
  replied: boolean;
  searchProgress?: number;
};

/** A owns persistence and identity. The port only acknowledges R operations. */
export class ReaderController implements ReaderBridge {
  private readonly iframe: HTMLIFrameElement;
  private readonly build: Readonly<ReaderBuild>;
  private readonly hostWindow: Window;
  private readonly createChannel: () => MessageChannel;
  private readonly clock: ReaderClock;
  private readonly uuid: () => string;
  private readonly beforeClose?: () => Promise<void>;
  private currentContext: Context;
  private currentState: ReaderState = 'idle';
  private port?: MessagePort;
  private transferredPort?: MessagePort;
  private expectedWindow: Window | null = null;
  private bound = false;
  private invalidated = false;
  private startTask?: Promise<void>;
  private resolveStart?: () => void;
  private rejectStart?: (error: Error) => void;
  private handshakeTimer?: Timer;
  private closeTask?: Promise<Reply | undefined>;
  private savingBeforeClose = false;
  private readonly listeners = new Set<(event: EventMessage) => void>();
  private readonly flights = new Map<string, Flight>();
  private readonly seenRequests = new Set<string>();
  private readonly seenReplies = new Set<string>();
  private lastEventId = 0;
  private opened = false;
  private openRequestId?: string;
  private searchRequestId?: string;

  constructor(options: ReaderControllerOptions) {
    this.iframe = options.iframe;
    this.build = Object.freeze({ ...options.build });
    this.hostWindow = options.window ?? window;
    this.createChannel = options.messageChannelFactory ?? (() => new MessageChannel());
    this.clock = options.clock ?? { setTimeout: this.hostWindow.setTimeout.bind(this.hostWindow), clearTimeout: this.hostWindow.clearTimeout.bind(this.hostWindow) };
    this.uuid = options.uuid ?? (() => crypto.randomUUID());
    this.beforeClose = options.beforeClose;
    const origins = parsePublicOrigins({ mode: this.build.appOrigin.startsWith('http:') ? 'development' : 'production', appOrigin: this.build.appOrigin, readerOrigin: this.build.readerOrigin });
    const handshake = parseWindowHandshake({ type: 'reader-ready', protocol: this.build.protocol, buildId: this.build.buildId });
    if (!origins.ok || !handshake.ok) throw new Error('INVALID_READER_BUILD');
    if (this.hostWindow.location && this.hostWindow.location.origin !== this.build.appOrigin) throw new Error('UNEXPECTED_APP_ORIGIN');
    this.currentContext = Object.freeze({ protocol: 1, session: this.uuid(), generation: 1 });
    if (!parsePortMessage({ ...this.currentContext, type: 'bound', buildId: this.build.buildId }).ok) throw new Error('INVALID_READER_CONTEXT');
  }

  get context(): Readonly<Context> { return this.currentContext; }
  get state(): ReaderState { return this.currentState; }

  start(): Promise<void> {
    if (this.savingBeforeClose) return Promise.reject(new Error('READER_CLOSING'));
    if (this.startTask) return this.startTask;
    if (this.currentState !== 'idle') return Promise.reject(new Error('READER_NOT_IDLE'));
    try {
      const url = new URL(this.iframe.src);
      if (url.origin !== this.build.readerOrigin || url.username || url.password || url.search || url.hash) throw new Error('UNEXPECTED_READER_URL');
      this.expectedWindow = this.iframe.contentWindow;
      if (!this.expectedWindow) throw new Error('READER_WINDOW_MISSING');
    } catch (error) {
      this.currentState = 'failed';
      return Promise.reject(error);
    }
    this.currentState = 'frameLoading';
    // ES2022 is the frozen project target (Promise.withResolvers is ES2024).
    this.startTask = new Promise<void>((resolve, reject) => { this.resolveStart = resolve; this.rejectStart = reject; });
    this.hostWindow.addEventListener('message', this.onWindowMessage);
    this.iframe.addEventListener('load', this.onFrameLoad);
    this.iframe.addEventListener('error', this.onFrameError);
    this.handshakeTimer = this.clock.setTimeout(() => this.fail(new Error('HANDSHAKE_TIMEOUT')), LIMITS.handshakeMs);
    return this.startTask;
  }

  private readonly onFrameLoad = (): void => {
    // A fresh navigation must never inherit an already authorized generation.
    if (this.bound) this.fail(new Error('READER_NAVIGATED'));
  };
  private readonly onFrameError = (): void => { this.fail(new Error('READER_FRAME_ERROR')); };

  private readonly onWindowMessage = (event: MessageEvent): void => {
    if (this.currentState !== 'frameLoading' || !isExpectedWindowEvent(event, this.build.readerOrigin, this.expectedWindow) || event.ports.length !== 0) return;
    const parsed = parseWindowHandshake(event.data);
    if (!parsed.ok || parsed.value.type !== 'reader-ready') return;
    if (parsed.value.buildId !== this.build.buildId) { this.fail(new Error('VERSION_MISMATCH')); return; }
    this.currentState = 'handshaking';
    try {
      const channel = this.createChannel();
      if (!channel.port1 || !channel.port2 || channel.port1 === channel.port2) throw new Error('INVALID_MESSAGE_CHANNEL');
      this.port = channel.port1;
      this.transferredPort = channel.port2;
      this.port.onmessage = this.onPortMessage;
      this.port.onmessageerror = this.onPortError;
      this.port.start();
      this.expectedWindow!.postMessage({ ...this.currentContext, type: 'reader-init', buildId: this.build.buildId }, this.build.readerOrigin, [channel.port2]);
    } catch (error) { this.fail(error instanceof Error ? error : new Error('HANDSHAKE_FAILED')); }
  };
  private readonly onPortError = (): void => { this.fail(new Error('READER_MESSAGE_ERROR')); };

  private readonly onPortMessage = (event: MessageEvent): void => {
    if (this.invalidated) return;
    const parsed = parsePortMessage(event.data);
    if (!parsed.ok) return;
    const message = parsed.value;
    if (message.session !== this.currentContext.session || message.generation !== this.currentContext.generation || message.protocol !== this.currentContext.protocol) return;
    if (message.type === 'bound') {
      if (this.bound || this.currentState !== 'handshaking' || message.buildId !== this.build.buildId) return;
      this.bound = true;
      this.currentState = 'opening';
      if (this.handshakeTimer !== undefined) this.clock.clearTimeout(this.handshakeTimer);
      this.handshakeTimer = undefined;
      this.hostWindow.removeEventListener('message', this.onWindowMessage);
      this.resolveStart?.();
      this.resolveStart = undefined;
      this.rejectStart = undefined;
      return;
    }
    if (!this.bound) return;
    if (message.type === 'reply') this.receiveReply(message);
    else if (message.type === 'event') this.receiveEvent(message);
  };

  command(payload: Command, signal?: AbortSignal): Promise<Reply> {
    return this.request({ ...this.currentContext, type: 'command', requestId: this.uuid(), payload }, signal);
  }

  request(request: Request, signal?: AbortSignal): Promise<Reply> {
    if (this.savingBeforeClose || this.currentState === 'closing') return Promise.reject(new Error('READER_CLOSING'));
    const parsed = parsePortMessage(request);
    if (!parsed.ok || parsed.value.type !== 'command') return Promise.reject(new Error('INVALID_READER_REQUEST'));
    // Use the parser's exact union, then clone before retaining caller-owned data.
    if (request.session !== this.currentContext.session || request.generation !== this.currentContext.generation || request.protocol !== this.currentContext.protocol || this.invalidated) return Promise.reject(new Error('STALE_READER_REQUEST'));
    if (this.seenRequests.has(request.requestId)) return Promise.reject(new Error('DUPLICATE_READER_REQUEST'));
    if (this.seenRequests.size >= LIMITS.maxSessionRequests) {
      this.fail(new Error('SESSION_LIMIT'));
      return Promise.reject(new Error('SESSION_LIMIT'));
    }
    if (signal?.aborted) return Promise.reject(new Error('READER_ABORTED'));
    if (request.payload.kind === 'close') {
      let snapshot: Request;
      try { snapshot = structuredClone(request); }
      catch { return Promise.reject(new Error('UNCLONEABLE_READER_REQUEST')); }
      return this.beginClose(snapshot, signal).then(reply => {
        if (!reply) throw new Error('NO_READER_CLOSE_REPLY');
        return reply;
      });
    }
    return this.send(request, signal);
  }

  private send(request: Request, signal?: AbortSignal, closing = false): Promise<Reply> {
    if (!this.bound || !this.port || this.invalidated || this.currentState === 'failed' || this.currentState === 'closed' || (this.currentState === 'closing' && !closing)) return Promise.reject(new Error('READER_NOT_AVAILABLE'));
    if (this.seenRequests.has(request.requestId)) return Promise.reject(new Error('DUPLICATE_READER_REQUEST'));
    if (this.seenRequests.size >= LIMITS.maxSessionRequests) {
      this.fail(new Error('SESSION_LIMIT'));
      return Promise.reject(new Error('SESSION_LIMIT'));
    }
    if (signal?.aborted) return Promise.reject(new Error('READER_ABORTED'));
    const kind = request.payload.kind;
    if (kind === 'openFile') {
      if (this.currentState !== 'opening' || this.opened) return Promise.reject(new Error('READER_ALREADY_OPENED'));
    } else if (!closing && this.currentState !== 'ready' && !['marks', 'style', 'getLocation', 'cancel', 'gotoCfi', 'approximateGoto'].includes(kind)) {
      return Promise.reject(new Error('READER_NOT_READY'));
    }
    if (kind === 'getLocation' && this.currentState === 'opening' && !this.opened) return Promise.reject(new Error('READER_NOT_READY'));
    if (kind === 'search' && this.searchRequestId) this.cancelFlight(this.searchRequestId, new Error('SEARCH_SUPERSEDED'));
    if (kind === 'cancel' && request.payload.kind === 'cancel') {
      const target = this.flights.get(request.payload.targetRequestId);
      if (target && ['openFile', 'search'].includes(target.request.payload.kind)) {
        this.finish(target, new Error('READER_CANCELLED'));
        if (target.request.payload.kind === 'openFile' && this.currentState !== 'closing') this.currentState = 'failed';
      }
    }
    let outgoing: Request;
    try { outgoing = structuredClone(request); }
    catch { return Promise.reject(new Error('UNCLONEABLE_READER_REQUEST')); }
    // Superseding search can synchronously send a cancel and consume the final ID.
    if (this.seenRequests.size >= LIMITS.maxSessionRequests) {
      this.fail(new Error('SESSION_LIMIT'));
      return Promise.reject(new Error('SESSION_LIMIT'));
    }
    this.seenRequests.add(request.requestId);
    if (kind === 'openFile') { this.opened = true; this.openRequestId = request.requestId; }
    if (kind === 'search') this.searchRequestId = request.requestId;
    return new Promise<Reply>((resolve, reject) => {
      const flight: Flight = { request: outgoing, resolve, reject, replied: false };
      this.flights.set(request.requestId, flight);
      this.arm(flight, kind === 'openFile' ? 30000 : 10000);
      if (signal) {
        const abort = () => this.cancelFlight(request.requestId, new Error('READER_ABORTED'));
        signal.addEventListener('abort', abort, { once: true });
        flight.unlisten = () => signal.removeEventListener('abort', abort);
      }
      try { this.port!.postMessage(outgoing); }
      catch { this.finish(flight, new Error('READER_POST_FAILED')); this.fail(new Error('READER_POST_FAILED')); }
    });
  }

  private arm(flight: Flight, milliseconds: number): void {
    if (flight.timer !== undefined) this.clock.clearTimeout(flight.timer);
    flight.timer = this.clock.setTimeout(() => {
      const error = new Error(`${flight.request.payload.kind.toUpperCase()}_TIMEOUT`);
      this.finish(flight, error);
      if (flight.request.payload.kind === 'openFile' || flight.request.payload.kind === 'search') this.fail(error);
    }, milliseconds);
  }

  private receiveReply(reply: Reply): void {
    if (this.seenReplies.has(reply.requestId)) return;
    const flight = this.flights.get(reply.requestId);
    if (!flight) return;
    const kind = flight.request.payload.kind;
    const asynchronous = kind === 'openFile' || kind === 'search' || kind === 'bookmarkHere';
    if ((reply.status === 'accepted' && !asynchronous) || (reply.status === 'completed' && asynchronous)) {
      this.fail(new Error('UNEXPECTED_REPLY_STATUS'));
      return;
    }
    this.seenReplies.add(reply.requestId);
    flight.replied = true;
    flight.resolve(reply);
    if (reply.status === 'rejected') {
      this.finish(flight);
      if (kind === 'openFile') this.fail(new Error(reply.code));
    } else if (reply.status === 'completed') this.finish(flight);
    else if (kind === 'search') this.arm(flight, 10000);
  }

  private receiveEvent(event: EventMessage): void {
    if (event.eventId <= this.lastEventId) return;
    if (event.eventId !== this.lastEventId + 1) { this.fail(new Error('EVENT_SEQUENCE_GAP')); return; }
    this.lastEventId = event.eventId;
    if (event.requestId !== null && !this.seenRequests.has(event.requestId)) return;
    const kind = event.payload.kind;
    const flight = event.requestId === null ? undefined : this.flights.get(event.requestId);
    if (['searchBatch', 'searchProgress', 'searchEnd'].includes(kind)) {
      if (!flight || flight.request.payload.kind !== 'search' || event.requestId !== this.searchRequestId || !flight.replied) return;
      if (kind === 'searchEnd') this.finish(flight);
      else if (event.payload.kind === 'searchProgress') {
        if (event.payload.fraction > (flight.searchProgress ?? -1)) {
          flight.searchProgress = event.payload.fraction;
          this.arm(flight, 10000);
        }
      } else if (event.payload.kind === 'searchBatch' && event.payload.hits.length > 0) this.arm(flight, 10000);
    }
    if (['metadata', 'toc', 'progressChapters', 'loadEnd'].includes(kind)) {
      if (!flight || flight.request.payload.kind !== 'openFile' || event.requestId !== this.openRequestId || !flight.replied || this.currentState !== 'opening') return;
      if (kind === 'loadEnd') {
        this.finish(flight);
        this.currentState = 'restoring';
        // Internal restoration must keep progressing while user commands are frozen for save.
        void this.send({ ...this.currentContext, type: 'command', requestId: this.uuid(), payload: { kind: 'getLocation' } }).then(reply => {
          if (this.currentState !== 'restoring') return;
          if (reply.status !== 'completed' || !reply.location) { this.fail(new Error('RESTORE_LOCATION_MISSING')); return; }
          this.currentState = 'ready';
        }, error => { if (this.currentState === 'restoring') this.fail(error instanceof Error ? error : new Error('RESTORE_FAILED')); });
      }
    }
    if (kind === 'bookmarkRequest' && event.requestId !== null) {
      if (!flight || flight.request.payload.kind !== 'bookmarkHere' || !flight.replied) return;
      this.finish(flight);
    }
    if (kind === 'error') {
      if (event.requestId !== null && !flight) return;
      if (flight) this.finish(flight, new Error(event.payload.kind === 'error' ? event.payload.code : 'READER_ERROR'));
      if (event.requestId === null || flight?.request.payload.kind === 'openFile') {
        this.notify(event);
        this.fail(new Error(event.payload.kind === 'error' ? event.payload.code : 'READER_ERROR'));
        return;
      }
    }
    if (kind === 'closed' && this.currentState !== 'closing') { this.fail(new Error('READER_CLOSED_UNEXPECTEDLY')); return; }
    this.notify(event.payload.kind === 'relocated' && this.currentState !== 'ready'
      ? { ...event, payload: { ...event.payload, readingAction: false } }
      : event);
  }

  private notify(event: EventMessage): void {
    for (const listener of [...this.listeners]) {
      // A subscriber cannot interrupt protocol bookkeeping or another subscriber.
      try { listener(structuredClone(event)); }
      catch { console.error('Reader subscriber failed'); }
    }
  }

  private finish(flight: Flight, error?: Error): void {
    if (flight.timer !== undefined) this.clock.clearTimeout(flight.timer);
    flight.unlisten?.();
    this.flights.delete(flight.request.requestId);
    if (this.searchRequestId === flight.request.requestId) this.searchRequestId = undefined;
    if (this.openRequestId === flight.request.requestId) this.openRequestId = undefined;
    if (error && !flight.replied) flight.reject(error);
  }

  private cancelFlight(requestId: string, error: Error): void {
    const flight = this.flights.get(requestId);
    if (!flight) return;
    const kind = flight.request.payload.kind;
    this.finish(flight, error);
    if (kind === 'openFile' || kind === 'search') {
      void this.send({ ...this.currentContext, type: 'command', requestId: this.uuid(), payload: { kind: 'cancel', targetRequestId: requestId } }, undefined, this.currentState === 'closing').then(reply => {
        if (reply.status === 'rejected' && this.currentState !== 'closing') this.fail(new Error(reply.code));
      }, cancelError => { if (this.currentState !== 'closed' && this.currentState !== 'closing') this.fail(cancelError instanceof Error ? cancelError : new Error('CANCEL_FAILED')); });
      if (kind === 'openFile' && this.currentState !== 'closing') this.currentState = 'failed';
    }
  }

  subscribe(listener: (event: EventMessage) => void): () => void {
    if (this.currentState === 'closed') return () => {};
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  }

  close(): Promise<void> { return this.beginClose().then(() => undefined); }

  private beginClose(request?: Request, signal?: AbortSignal): Promise<Reply | undefined> {
    if (this.closeTask) return this.closeTask;
    if (this.currentState === 'closed') return Promise.resolve(undefined);
    this.savingBeforeClose = true;
    let saved = false;
    const task = (async () => {
      try { await this.beforeClose?.(); }
      catch (error) {
        // Preserve the current live reader state, including progress/failure reached during save.
        this.savingBeforeClose = false;
        throw error;
      }
      saved = true;
      this.savingBeforeClose = false;
      if (this.invalidated) return undefined;
      this.currentState = 'closing';
      try {
        for (const flight of [...this.flights.values()]) {
          // Retire local timers/promises only. R's unique close enters closing
          // before it aborts open/search; a preceding cancel would fail R's open session.
          if (flight.request.payload.kind === 'search' || flight.request.payload.kind === 'openFile') this.finish(flight, new Error('READER_CLOSING'));
        }
        if (!this.bound || !this.port || this.invalidated) return undefined;
        const closeRequest: Request = request ?? { ...this.currentContext, type: 'command', requestId: this.uuid(), payload: { kind: 'close' } };
        const reply = await this.send(closeRequest, signal, true);
        if (reply.status !== 'completed') throw new Error(reply.status === 'rejected' ? reply.code : 'INVALID_CLOSE_REPLY');
        return reply;
      } finally { this.destroy(); }
    })();
    this.closeTask = task;
    // Also clear a synchronous throw that happened before task assignment.
    void task.catch(() => { if (!saved && this.closeTask === task) this.closeTask = undefined; });
    return task;
  }

  private fail(error: Error): void {
    if (this.currentState === 'closed' || this.invalidated) return;
    this.currentState = 'failed';
    this.disposeTransport(error);
    // Failure never removes A's iframe/page or claims persistence succeeded.
  }

  private disposeTransport(error: Error): void {
    if (this.handshakeTimer !== undefined) this.clock.clearTimeout(this.handshakeTimer);
    this.handshakeTimer = undefined;
    this.hostWindow.removeEventListener('message', this.onWindowMessage);
    this.iframe.removeEventListener('load', this.onFrameLoad);
    this.iframe.removeEventListener('error', this.onFrameError);
    this.rejectStart?.(error);
    this.rejectStart = undefined;
    this.resolveStart = undefined;
    for (const flight of [...this.flights.values()]) this.finish(flight, error);
    if (this.port) { this.port.onmessage = null; this.port.onmessageerror = null; this.port.close(); }
    this.transferredPort?.close();
    this.port = undefined;
    this.transferredPort = undefined;
    this.bound = false;
  }

  destroy(): void {
    if (this.currentState === 'closed') return;
    this.disposeTransport(new Error('READER_DESTROYED'));
    this.invalidated = true;
    this.currentContext = Object.freeze({ ...this.currentContext, generation: this.currentContext.generation + 1 });
    this.listeners.clear();
    this.seenRequests.clear();
    this.seenReplies.clear();
    this.iframe.remove();
    this.expectedWindow = null;
    this.currentState = 'closed';
  }
}
