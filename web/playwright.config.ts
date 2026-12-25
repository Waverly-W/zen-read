import { defineConfig, devices } from '@playwright/test';
import { fileURLToPath } from 'node:url';
const web = fileURLToPath(new URL('.', import.meta.url));
export default defineConfig({
  testDir: './test/browser', forbidOnly: true, fullyParallel: false,
  use: { baseURL: 'http://localhost:4173', trace: 'retain-on-failure' },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
    { name: 'firefox', use: { ...devices['Desktop Firefox'] } },
    { name: 'chrome', use: { ...devices['Desktop Chrome'], channel: 'chrome' } },
    // ZEN_READ_EDGE: an Edge that was unpacked instead of installed.
    { name: 'edge', use: { ...devices['Desktop Chrome'], ...(process.env.ZEN_READ_EDGE ? { launchOptions: { executablePath: process.env.ZEN_READ_EDGE } } : { channel: 'msedge' }) } },
  ],
  webServer: [
    { command: 'python3 deploy/pair/relay.py --port 4176 --origin http://localhost:4173', cwd: web, port: 4176, reuseExistingServer: false, timeout: 30_000 },
    { command: 'node scripts/serve.mjs', cwd: web, url: 'http://localhost:4173/app/', reuseExistingServer: false, timeout: 30_000 },
    { command: 'node test/fixtures/dav/server.mjs', cwd: web, url: 'http://localhost:4175', reuseExistingServer: false, timeout: 30_000 },
  ],
});
