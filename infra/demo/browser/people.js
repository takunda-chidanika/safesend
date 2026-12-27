// The people of the story: their logins, and what their browsers must never do or keep.
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { expect } from '@playwright/test';

const ROOT = fileURLToPath(new URL('../../../', import.meta.url));

/** Only the path. The rest of an address can hold a one-time login code. */
export const pathOf = (address) => (URL.canParse(address) ? new URL(address).pathname : '');

export const expectPath = (page, path) =>
  expect.poll(() => pathOf(page.url()), { message: `the browser goes to ${path}` }).toBe(path);

/**
 * Opens a page behind the login. The browser goes to Keycloak and back on the way, with a login code in the address,
 * and Playwright's messages quote every address. So the original error is dropped. Checks elsewhere do not do this:
 * if the browser goes to the login page during one of them, only clean-reporter.js keeps the code out.
 */
export async function open(page, path, expected) {
  try {
    await page.goto(path);
    await expect(expected).toBeVisible();
  } catch {
    throw new Error(`open: ${path} did not show what it should. The browser stopped at ${pathOf(page.url())}`);
  }
}

/** From the Keycloak container, which already has it. So it is in no argument, no setting and no file. */
function passwordFrom(variable) {
  const command = ['compose', 'exec', '-T', 'keycloak', 'printenv', variable];
  const options = { cwd: ROOT, encoding: 'utf8', timeout: 30_000, stdio: ['ignore', 'pipe', 'ignore'] };
  try {
    return execFileSync('docker', command, options).replace(/\n$/, '');
  } catch {
    throw new Error(`login: could not read ${variable} from the Keycloak container`);
  }
}

/** A person with their own browser window, logged in. Every error in the console is added to `problems`. */
export async function logIn(browser, user, variable, problems) {
  const password = passwordFrom(variable);
  const context = await browser.newContext();
  context.on('console', (message) => {
    if (message.type() !== 'error') return;
    problems.push(`${user} ${pathOf(message.location().url)} ${message.text().split(/[?#]/)[0]}`);
  });
  context.on('weberror', (error) => problems.push(`${user} page error: ${error.error().message}`));
  const page = await context.newPage();
  try {
    await page.goto('/');
    await page.getByRole('button', { name: 'Log in' }).click();
    await page.locator('#username').fill(user);
    // Not fill(): Playwright writes what it fills in into its error messages. The field is filled, sent and emptied
    // in one go, so nothing that looks at the page, such as Playwright's own snapshot, can find the password there.
    await page.locator('#password').evaluate((field, text) => {
      field.value = text;
      field.form.requestSubmit(document.querySelector('#kc-login'));
      field.value = '';
    }, password);
    await expect(page.getByRole('button', { name: 'Log out' })).toBeVisible();
    return page;
  } catch {
    // Without the original error, because it can quote the login page or an address with a login code.
    const path = pathOf(page.url());
    await context.close();
    throw new Error(`login: ${user} did not get in. The browser stopped at ${path}`);
  }
}

/** Only names are read out of the browser, so a token that is found is not printed. */
export async function expectNothingStored(page) {
  const found = await page.evaluate(async () => ({
    local: Object.keys(localStorage),
    session: Object.keys(sessionStorage),
    databases: (await indexedDB.databases()).map(({ name }) => name),
    tokenInCookie: document.cookie.includes('eyJ'),
  }));
  expect(found, 'browser storage is empty').toEqual({ local: [], session: [], databases: [], tokenInCookie: false });
}

/** For a failed run. Never of the login page. */
export async function photograph(browser, testInfo) {
  const pages = browser.contexts().flatMap((context) => context.pages());
  for (const [index, page] of pages.entries()) {
    if (pathOf(page.url()).startsWith('/auth')) continue;
    const path = testInfo.outputPath(`page-${index + 1}.png`);
    await page.screenshot({ path, fullPage: true }).then(() => console.log(`Screenshot: ${path}`), () => undefined);
  }
}
