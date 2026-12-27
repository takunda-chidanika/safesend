import { defineConfig } from '@playwright/test';

// Otherwise Playwright writes the text of an open page, with the content of its fields, to error-context.md when a
// test fails. A failed expect() still adds the part of the page that it looked at, so logIn() also empties the field.
process.env.PLAYWRIGHT_NO_COPY_PROMPT = '1';

export default defineConfig({
  testDir: '.',
  outputDir: 'test-results',
  // Every try spends money, so a failed run is never repeated by itself.
  retries: 0,
  workers: 1,
  forbidOnly: true,
  timeout: 90_000,
  // The payments page asks every 2 seconds at first, and later every 10.
  expect: { timeout: 20_000 },
  // Only text. A report with traces or videos could show a password or a token.
  reporter: [['list', { printSteps: true }]],
  use: {
    baseURL: 'http://localhost:8080',
    browserName: 'chromium',
    // The whole browser without a window, not the smaller "headless shell".
    channel: 'chromium',
    actionTimeout: 15_000,
    navigationTimeout: 20_000,
    trace: 'off',
    video: 'off',
    // The test takes its own, because this setting would also photograph the login page.
    screenshot: 'off',
  },
});
