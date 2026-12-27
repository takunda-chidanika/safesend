// The whole story in a real browser: customer 1 sends money, a person checks it, and customer 2 gets it.
// Run it with infra/demo/story.sh, which first checks that everything it needs is there.
import { randomInt } from 'node:crypto';
import { expect, test } from '@playwright/test';
import { expectNothingStored, expectPath, logIn, open, pathOf, photograph } from './people.js';

const RECIPIENT = '1000000002';

// Money is whole cents in a BigInt, or text as the page shows it. Never a number with decimals.
const typed = (cents) => `${cents / 100n}.${String(cents % 100n).padStart(2, '0')}`;
const shown = (cents) => `${typed(cents).replace(/\B(?=(\d{3})+[.])/g, ',')} USD`;
function toCents(text) {
  const [, whole, decimals] = /^([\d,]+)[.](\d{2}) USD$/.exec(text) ?? [];
  if (!whole) throw new Error(`"${text}" is not an amount in USD`);
  return BigInt(whole.replaceAll(',', '') + decimals);
}

/** The three amounts of the account on the payments page, read at one moment. */
async function moneyOf(page) {
  await expect(page.getByRole('heading', { name: /^Account ending in/ })).toHaveCount(1);
  const rows = await page
    .locator('.account dl > div')
    .evaluateAll((all) => all.map((row) => ['dt', 'dd'].map((tag) => row.querySelector(tag).textContent.trim())));
  const { Available, 'Reserved for open payments': Reserved, Balance } = Object.fromEntries(rows);
  return { available: toCents(Available), reserved: toCents(Reserved), balance: toCents(Balance) };
}

async function expectMoney(page, { available, reserved, balance }) {
  const texts = (money) => Object.values(money).map(shown).join(', ');
  await expect
    .poll(async () => texts(await moneyOf(page)), { message: 'available, reserved and balance' })
    .toBe(texts({ available, reserved, balance }));
}

const payments = (page, amount) =>
  page.locator('app-recent-payments li').filter({ has: page.getByText(shown(amount), { exact: true }) });

async function send(page, amount) {
  await page.getByLabel("Recipient's account number").fill(RECIPIENT);
  await page.getByLabel('Amount in USD').fill(typed(amount));
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('button', { name: 'Send now' }).click();
}

const isPayment = (request) => request.method() === 'POST' && pathOf(request.url()) === '/api/transfers';

/** Presses "Refresh" and gives the list that the wallet answers to a question asked after that. */
async function refresh(page) {
  const asked = page.waitForRequest((request) => request.method() === 'GET' && pathOf(request.url()) === '/api/transfers');
  await page.getByRole('button', { name: 'Refresh' }).click();
  return (await (await asked).response()).json();
}

/** Random cents, so that a run finds its own payments among those of earlier runs. */
async function newAmount(from, pages) {
  for (;;) {
    const amount = from + BigInt(randomInt(1, 1000));
    const seen = await Promise.all(pages.map((page) => payments(page, amount).count()));
    if (seen.every((count) => count === 0)) return amount;
  }
}

test.afterEach(async ({ browser }, testInfo) => {
  if (testInfo.status !== testInfo.expectedStatus) await photograph(browser, testInfo);
});

test('the story', async ({ browser }) => {
  const problems = [];
  const expected = [];
  let customer1, customer2, analyst, held, small, before1, before2, heldId;

  await test.step('customer 1 and customer 2 log in, and no token is stored', async () => {
    customer1 = await logIn(browser, 'customer1', 'DEMO_CUSTOMER_PASSWORD', problems);
    customer2 = await logIn(browser, 'customer2', 'DEMO_CUSTOMER_PASSWORD', problems);
    for (const page of [customer1, customer2]) {
      await expectPath(page, '/payments');
      await expectNothingStored(page);
    }
    before1 = await moneyOf(customer1);
    before2 = await moneyOf(customer2);
    held = await newAmount(600_000n, [customer1, customer2]);
    small = await newAmount(1_000n, [customer1, customer2]);
  });

  await test.step('customer 1 sends about 6000, and sees that a person is checking it', async () => {
    const answered = customer1.waitForResponse((response) => isPayment(response.request()));
    await send(customer1, held);
    heldId = (await (await answered).json()).id;
    await expect(payments(customer1, held)).toContainText('Being checked by a person');
    await expectMoney(customer1, {
      available: before1.available - held,
      reserved: before1.reserved + held,
      balance: before1.balance,
    });
  });

  await test.step('customer 2 does not see it', async () => {
    const { transfers } = await refresh(customer2);
    expect(transfers.map(({ amount }) => amount), 'the answer of the wallet').not.toContain(typed(held));
    await expect(payments(customer2, held)).toHaveCount(0);
    await expectMoney(customer2, before2);
  });

  await test.step('the analyst finds the case, and cannot approve it without a note', async () => {
    analyst = await logIn(browser, 'analyst1', 'DEMO_ANALYST_PASSWORD', problems);
    await expectPath(analyst, '/cases');
    await expectNothingStored(analyst);
    // The longest held case comes first, so the last one is ours.
    const link = analyst.getByRole('link', { name: `Open case: ${shown(held)}` }).last();
    // This list does not update by itself, and a new case can take some seconds.
    await expect(async () => {
      await analyst.getByRole('button', { name: 'Refresh' }).click();
      await expect(link).toBeVisible({ timeout: 2_000 });
    }, 'the case is in the list, which shows only the longest held ones if there are very many').toPass({ timeout: 30_000 });
    await link.click();
    await expect(analyst.getByText(heldId, { exact: true })).toBeVisible();

    await analyst.getByRole('button', { name: 'Approve...' }).click();
    await expect(analyst.getByText('Write a note first.')).toBeVisible();
    await expect(analyst.getByRole('dialog')).toHaveCount(0);
  });

  await test.step('the analyst approves it with a note', async () => {
    const decisions = [];
    analyst.on('request', (request) => pathOf(request.url()).endsWith('/resolve') && decisions.push(request.postDataJSON()));
    const note = 'Known recipient, checked by phone';
    await analyst.getByLabel('Note').fill(note);
    await analyst.getByRole('button', { name: 'Approve...' }).click();
    await expect(analyst.getByRole('dialog')).toContainText(`${shown(held)} will be sent to the recipient.`);
    expect(decisions, 'nothing is sent before the confirmation').toEqual([]);
    await analyst.getByRole('button', { name: 'Approve payment' }).click();
    await expect(analyst.getByText('Your decision is saved.')).toBeVisible();
    expect(decisions).toEqual([{ decision: 'APPROVE', note }]);
  });

  await test.step('customer 1 sees "Completed" without a click, and customer 2 sees it arrive', async () => {
    await expect(payments(customer1, held).getByText('Completed', { exact: true })).toBeVisible();
    await refresh(customer2);
    await expect(payments(customer2, held)).toContainText('Received from');
    await expect(payments(customer2, held).getByText('Completed', { exact: true })).toBeVisible();
  });

  await test.step('an answer gets lost, and "Try again" finds the same payment', async () => {
    const keys = [];
    const answers = [];
    // Only the first one: the wallet gets the payment, but the browser never hears of it.
    await customer1.route(isPaymentAddress, async (route) => {
      if (!isPayment(route.request())) return route.fallback();
      try {
        keys.push(route.request().headers()['idempotency-key']);
        const response = await route.fetch();
        answers.push((await response.json()).id);
        if (keys.length > 1) return await route.fulfill({ response });
        expected.push('customer1 /api/transfers Failed to load resource: net::ERR_FAILED');
        return await route.abort();
      } catch {
        // Without the original error, because it quotes the request with its token.
        throw new Error('the payment could not be passed on to the wallet, or its answer could not be read');
      }
    });
    await send(customer1, small);
    await expect(customer1.getByRole('heading', { name: 'We do not know if your payment went through' })).toBeVisible();
    await expect(payments(customer1, small).getByText('Completed', { exact: true })).toBeVisible();

    await customer1.locator('app-send-money').getByRole('button', { name: 'Try again' }).click();
    await expect(customer1.getByText('SafeSend had already received your payment')).toBeVisible();
    expect(keys, 'two tries').toHaveLength(2);
    expect(keys[0], 'every payment has a key').toBeTruthy();
    expect(keys[1], 'the same key again').toBe(keys[0]);
    expect(answers[1], 'the same payment again').toBe(answers[0]);

    const { transfers } = await refresh(customer1);
    expect(transfers.filter(({ amount }) => amount === typed(small)), 'in the list once').toHaveLength(1);
    await expect(payments(customer1, small)).toHaveCount(1);
    await customer1.unroute(isPaymentAddress);
  });

  await test.step('both balances changed by exactly what was sent', async () => {
    const sent = held + small;
    await expectMoney(customer1, {
      available: before1.available - sent,
      reserved: before1.reserved,
      balance: before1.balance - sent,
    });
    await refresh(customer2);
    await expectMoney(customer2, {
      available: before2.available + sent,
      reserved: before2.reserved,
      balance: before2.balance + sent,
    });
  });

  await test.step('customer 1 opens /cases by hand, and lands on the payments', async () => {
    await open(customer1, '/cases', customer1.getByRole('heading', { name: 'Payments', exact: true }));
    await expectPath(customer1, '/payments');
    await expect(customer1.getByRole('link', { name: 'Cases' })).toHaveCount(0);
  });

  await test.step('after logging out nothing of customer 1 is left, and a second tab has ended too', async () => {
    const secondTab = await customer1.context().newPage();
    await open(secondTab, '/payments', payments(secondTab, held));
    const tabs = [customer1, secondTab];
    for (const tab of tabs) {
      await expect(payments(tab, held)).toHaveCount(1);
      await expectNothingStored(tab);
    }
    await customer1.getByRole('button', { name: 'Log out' }).click();
    await expect(secondTab.getByText('Your login was ended in another tab.')).toBeVisible();
    for (const tab of tabs) {
      await expect(tab.getByRole('heading', { name: 'Welcome to SafeSend' })).toBeVisible();
      await expectPath(tab, '/');
      const text = await tab.locator('html').textContent();
      for (const left of [shown(held), shown(small), 'customer1', 'ending in']) expect(text).not.toContain(left);
      await expectNothingStored(tab);
    }
    // Keycloak has forgotten the person too: it asks for the password again.
    await open(secondTab, '/payments', secondTab.locator('#password'));
  });

  await test.step('no errors in the browser, except for the answer that was lost on purpose', () => {
    expect(problems).toEqual(expected);
  });
});

function isPaymentAddress(address) {
  return address.pathname === '/api/transfers';
}
