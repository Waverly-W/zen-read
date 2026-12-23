import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { sharedConfig } from './vite.shared';
const app = fileURLToPath(new URL('./app', import.meta.url));
export default defineConfig(({ mode }) => {
  const shared = sharedConfig('app', mode);
  // The M0 page is the regression bench for the reader bridge; deployed builds do not contain it.
  const input = [path.join(app, 'index.html'), ...(mode === 'development' ? [path.join(app, 'm0.html')] : [])];
  return { ...shared, plugins: [react()], build: { ...shared.build, rollupOptions: { input } } };
});
