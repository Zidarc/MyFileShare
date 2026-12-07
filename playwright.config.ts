import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: 'e2e',
  // Uses the installed Chrome instead of downloading Playwright's Chromium.
  use: { baseURL: 'http://localhost:8787', channel: 'chrome' },
  webServer: {
    command: 'npm run build && npm run dev:hub',
    url: 'http://localhost:8787',
    reuseExistingServer: true,
    timeout: 120_000,
  },
});
