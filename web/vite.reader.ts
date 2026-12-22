import { defineConfig } from 'vite';
import { sharedConfig } from './vite.shared';
export default defineConfig(({ mode }) => sharedConfig('reader', mode));
