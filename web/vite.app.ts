import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { sharedConfig } from './vite.shared';
export default defineConfig(({ mode }) => ({ ...sharedConfig('app', mode), plugins: [react()] }));
