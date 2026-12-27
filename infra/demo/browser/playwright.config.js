import { defineConfig } from '@playwright/test';

// Otherwise Playwright writes the text of an open page, with the content of its fields, to error-context.md when a
// test fails. The reporter deletes that file, but a run that is killed does not get that far.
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
  // Our own, because the others print tokens and login codes. Do not choose another one or a trace on the command line.
  reporter: './clean-reporter.js',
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
