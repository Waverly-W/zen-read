import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const webRoot = fileURLToPath(new URL('../../', import.meta.url));
const environmentModule = new URL('../../scripts/build-environment.mjs', import.meta.url).href;
// Keep the same source for every inherited environment, and import Vite before
// fixing NODE_ENV just like build.mjs. Resolving config does not run a build.
const probe = `
  import { resolveConfig } from 'vite';
  import { configureBuildEnvironment } from ${JSON.stringify(environmentModule)};
  configureBuildEnvironment();
  const config = await resolveConfig({
    configFile: false, envFile: false, envPrefix: [], logLevel: 'silent',
    mode: process.argv[1],
  }, 'build', 'production', 'production');
  console.log(JSON.stringify({
    nodeEnv: process.env.NODE_ENV,
    mode: config.mode,
    isProduction: config.isProduction,
    dev: config.env.DEV,
    prod: config.env.PROD,
  }));
`;

const inheritedEnvironments = ['development', 'test', '', undefined, 'production'];

describe.each(['production', 'development'])('静态构建 --mode %s', mode => {
  it.each(inheritedEnvironments)('继承 NODE_ENV=%s 仍使用生产编译语义', inherited => {
    const env = { ...process.env };
    if (inherited === undefined) delete env.NODE_ENV;
    else env.NODE_ENV = inherited;
    const result = spawnSync(process.execPath, ['--input-type=module', '--eval', probe, mode], {
      cwd: webRoot,
      env,
      encoding: 'utf8',
      timeout: 15_000,
    });
    expect(result.error).toBeUndefined();
    expect(result.status, result.stderr).toBe(0);
    expect(JSON.parse(result.stdout)).toEqual({
      nodeEnv: 'production', mode, isProduction: true, dev: false, prod: true,
    });
  }, 20_000);
});
