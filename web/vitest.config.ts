import { defineConfig } from 'vitest/config';
import { syncAliases } from './vite.shared';
export default defineConfig({
  resolve: { alias: syncAliases },
  test: { environment: 'node', include: ['test/unit/**/*.test.ts'], passWithNoTests: false },
});
