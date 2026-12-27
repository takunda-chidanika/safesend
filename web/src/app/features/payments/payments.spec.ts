import { provideHttpClient, withInterceptors } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  TestRequest,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { FakeKeycloak } from '../../../testing/fake-keycloak';
import { App } from '../../app';
import { routes } from '../../app.routes';
import { registerIcons } from '../../core/icons';
import { KEYCLOAK } from '../../core/keycloak';
import { Session } from '../../core/session';
import { tokenInterceptor } from '../../core/token-interceptor';
import { Payments } from './payments';
import { Updates } from './updates';
import { Account, Transfer } from './wallet';

const account = (last: number, available = '9900.00'): Account => ({
  id: `account-${last}`,
  accountNumber: `******000${last}`,
  balance: '10000.00',
  reserved: '100.00',
  available,
  currency: 'USD',
});
const transfer = (id: string, change: Partial<Transfer> = {}): Transfer => ({
  id,
  direction: 'SENT',
  otherAccountNumber: '******0002',
  amount: '100.00',
  currency: 'USD',
  status: 'COMPLETED',
  occurredAt: '2026-12-27T10:15:00.123456Z',
  ...change,
});

describe('Payments', () => {
  let server: HttpTestingController;
  let fixture: ComponentFixture<Payments>;
  let keycloak: FakeKeycloak;
  const page = () => fixture.nativeElement as HTMLElement;
  const text = () => page().textContent.replace(/\s+/g, ' ');

  /** Not whenStable: it would also wait for answers that the test has not given yet. */
  const settle = () => new Promise((resolve) => setTimeout(resolve, 30));
  const button = (label: string) =>
    [...page().querySelectorAll('button')].find((item) => item.textContent.trim() === label);
  const click = async (label: string) => {
    const found = button(label);
    if (!found) throw new Error(`No button "${label}" in: ${text()}`);
    found.click();
    await settle();
  };
  const input = (label: string) => {
    const field = [...page().querySelectorAll('mat-form-field')].find((item) =>
      item.querySelector('label')?.textContent.includes(label),
    );
    return field?.querySelector<HTMLInputElement | HTMLSelectElement>('input, select');
  };
  const type = async (label: string, value: string) => {
    const element = input(label)!;
    element.value = value;
    element.dispatchEvent(new Event('input'));
    element.dispatchEvent(new Event('blur'));
    await settle();
  };
  const loads = () => server.match({ method: 'GET', url: '/api/transfers' });
  const answer = async (
    transfers: Transfer[] = [],
    accounts: Account[] = [account(1)],
    hasMore = false,
  ) => {
    server.expectOne({ method: 'GET', url: '/api/transfers' }).flush({ transfers, hasMore });
    await settle();
    server.expectOne('/api/accounts').flush({ accounts });
    await settle();
  };
  /** Asks for the list, and answers. */
  const answerNext = async (transfers: Transfer[]) => {
    document.dispatchEvent(new Event('visibilitychange'));
    await settle();
    await answer(transfers);
  };
  const waiting = () => {
    let found = false;
    server.match((request) => {
      found ||= request.method === 'GET';
      return false;
    });
    return found;
  };
  const news = () =>
    page()
      .querySelector('app-recent-payments .cdk-visually-hidden')
      ?.textContent.replace(/\s+/g, ' ')
      .trim();
  const posts = () => server.match({ method: 'POST', url: '/api/transfers' });
  const onlyPost = (): TestRequest => {
    const all = posts();
    expect(all).toHaveLength(1);
    return all[0];
  };
  const key = (post: TestRequest) => post.request.headers.get('Idempotency-Key');
  const refuse = async (post: TestRequest, status: number, detail = 'Use the key') => {
    if (status) post.flush({ detail }, { status, statusText: 'x' });
    else post.error(new ProgressEvent('error'));
    await settle();
  };
  const fillIn = async (amount = '100.5', recipient = '1000000002') => {
    await type('Recipient', recipient);
    await type('Amount', amount);
    await click('Continue');
  };

  beforeEach(async () => {
    keycloak = new FakeKeycloak().loggedInAs('customer');
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([tokenInterceptor])),
        provideHttpClientTesting(),
        { provide: KEYCLOAK, useFactory: () => keycloak.asKeycloak() },
      ],
    });
    server = TestBed.inject(HttpTestingController);
    await TestBed.inject(Session).start();
    fixture = TestBed.createComponent(Payments);
    await settle();
  });

  afterEach(() => vi.restoreAllMocks());

  describe('sending', () => {
    beforeEach(() => answer());

    it('sends nothing before the confirmation, which names amount and recipient', async () => {
      await type('Recipient', '1000000002');
      await type('Amount', '1000.5');
      expect(text()).toContain('Will be sent: 1,000.50 USD');
      await click('Continue');

      expect(text()).toContain('1,000.50 USD to the account ending in 0002');
      expect(text()).toContain('from your account ending in 0001');
      expect(document.activeElement?.textContent).toBe('Check your payment');
      expect(posts()).toHaveLength(0);

      await click('Send now');
      const post = onlyPost();
      expect(post.request.body).toEqual({
        senderAccountId: 'account-1',
        recipientAccountNumber: '1000000002',
        amount: '1000.50',
        currency: 'USD',
      });
      expect(key(post)).toMatch(/^[A-Za-z0-9_-]{1,64}$/);
    });

    it('goes back to the filled-in form', async () => {
      await fillIn();
      await click('Back');
      expect(input('Recipient')?.value).toBe('1000000002');
      expect(input('Amount')?.value).toBe('100.5');
      expect(posts()).toHaveLength(0);
    });

    it('shows a mistake beside its field and goes there', async () => {
      await fillIn('1.005', '123');
      const errors = [...page().querySelectorAll('mat-error')].map((item) => item.textContent.trim());
      expect(errors).toEqual([
        'Enter an account number with 10 digits.',
        'Enter only digits, and a point for cents, such as 100.50.',
      ]);
      expect(document.activeElement).toBe(input('Recipient'));
      expect(input('Recipient')?.getAttribute('aria-describedby')).toBe(
        page().querySelector('mat-error')?.id,
      );
      expect(button('Send now')).toBeUndefined();
    });

    it('makes one request from several clicks', async () => {
      await fillIn();
      const send = button('Send now')!;
      send.click();
      send.click();
      await settle();
      send.click();
      await settle();
      onlyPost();
      expect(button('Send now')).toBeUndefined();
      expect(button('Continue')).toBeUndefined();
      expect(text()).toContain('Leaving this page may not stop the payment');
    });

    it('does not take the second click of a double click as the confirmation', async () => {
      await fillIn();
      button('Send now')!.dispatchEvent(new MouseEvent('click', { detail: 2 }));
      await settle();
      expect(posts()).toHaveLength(0);
    });

    it('empties the form after success, refreshes, and uses a new key next time', async () => {
      await fillIn();
      await click('Send now');
      const first = onlyPost();
      first.flush({ status: 'PENDING' }, { status: 202, statusText: 'Accepted' });
      await settle();

      expect(text()).toContain('accepted your payment of 100.50 USD to the account ending in 0002');
      expect(input('Recipient')?.value).toBe('');
      expect(page().querySelector('mat-error')).toBeNull();
      await answer([transfer('t1', { status: 'PENDING' })]);

      await fillIn();
      expect(text()).not.toContain('accepted your payment');
      await click('Send now');
      expect(key(onlyPost())).not.toBe(key(first));
    });

    it.each([
      [400, 'The request is not valid'],
      [404, 'Account not found'],
      [409, 'This key was used for a different payment'],
      [422, 'Not enough money available'],
    ])('shows the refusal %i and uses a new key next time', async (status, detail) => {
      await fillIn();
      await click('Send now');
      const first = onlyPost();
      await refuse(first, status, detail);

      expect(page().querySelector('[role=alert]')?.textContent).toBe(
        `This payment was not made. ${detail}.`,
      );
      expect(input('Amount')?.value).toBe('100.5');
      await click('Continue');
      await click('Send now');
      expect(key(onlyPost())).not.toBe(key(first));
    });

    it.each([0, 401, 403, 408, 429, 500, 502, 503, 504])(
      'keeps the same payment and key after the unclear result %i',
      async (status) => {
        await fillIn();
        await click('Send now');
        const first = onlyPost();
        await refuse(first, status);

        expect(document.activeElement?.textContent).toContain('We do not know');
        expect(text()).not.toContain(status >= 429 ? 'Use the key' : 'was not made');
        // Locked: nothing to correct, and only these two ways on.
        expect(page().querySelector('app-send-money input')).toBeNull();
        expect(button('Start a new payment')).toBeDefined();

        if (status === 401) return; // The login has ended, and the page goes away.
        await click('Try again');
        const second = onlyPost();
        expect(key(second)).toBe(key(first));
        expect(second.request.serializeBody()).toBe(first.request.serializeBody());
        await refuse(second, 504);
        await click('Try again');
        expect(key(onlyPost())).toBe(key(first));
      },
    );

    it('treats an accepted answer that broke off as unclear', async () => {
      await fillIn();
      await click('Send now');
      const first = onlyPost();
      // What HttpClient reports when it cannot read the body.
      first.error(new ProgressEvent('error'), { status: 202, statusText: 'Accepted' });
      await settle();
      await click('Try again');
      expect(key(onlyPost())).toBe(key(first));
    });

    it.each(['REJECTED', 'COMPLETED', 'IN_REVIEW'])(
      'says that SafeSend already had a repeated payment, without its status %s',
      async (status) => {
        await fillIn();
        await click('Send now');
        await refuse(onlyPost(), 504);
        await click('Try again');
        onlyPost().flush({ id: 't1', status }, { status: 202, statusText: 'Accepted' });
        await settle();
        const message = page().querySelector('app-send-money [role=status]')?.textContent;
        expect(message?.replace(/\s+/g, ' ').trim()).toBe(
          'SafeSend had already received your payment of 100.50 USD to the account ending in 0002. ' +
            'Its status is under "Recent payments".',
        );
        expect(input('Recipient')?.value).toBe('');
      },
    );

    it.each([null, {}, { status: 'constructor' }, 'text'])(
      'treats an answer without a known status as unclear: %j',
      async (body) => {
        await fillIn();
        await click('Send now');
        const first = onlyPost();
        first.flush(body, { status: 202, statusText: 'Accepted' });
        await settle();
        await click('Try again');
        expect(key(onlyPost())).toBe(key(first));
      },
    );

    it.each([
      [422, 'Not enough money available'],
      [409, 'This key was used for a different payment'],
    ])('stays locked when an unclear try is followed by the refusal %i', async (status, detail) => {
      await fillIn();
      await click('Send now');
      const first = onlyPost();
      await refuse(first, 0);
      await click('Try again');
      await refuse(onlyPost(), status, detail);

      expect(text()).not.toContain('was not made');
      const alert = page().querySelector('app-send-money [role=alert]')?.textContent;
      expect(alert).toContain(`This try was refused. ${detail}.`);
      expect(alert).toContain('An earlier try may still go through');
      expect(alert).toContain('Recent payments');
      expect(page().querySelector('app-send-money input')).toBeNull();
      await click('Try again');
      expect(key(onlyPost())).toBe(key(first));
    });

    it('forgets the unclear try with the next payment', async () => {
      await fillIn();
      await click('Send now');
      await refuse(onlyPost(), 0);
      await click('Start a new payment');
      await click('Yes, start a new payment');
      await fillIn();
      await click('Send now');
      await refuse(onlyPost(), 422, 'Not enough money available');
      expect(text()).toContain('This payment was not made. Not enough money available.');
    });

    /** The next update by itself, 2 seconds later. */
    const appears = async () => {
      await vi.waitFor(() => expect(waiting()).toBe(true), 3_000);
      await answer([transfer('t1', { status: 'PENDING' })]);
      expect(page().querySelectorAll('li')).toHaveLength(1);
      expect(news()).toContain('100.00 USD to the account ending in 0002: Being processed.');
    };

    it('loads the list when the confirmation opens', async () => {
      await fillIn();
      expect(loads()).toHaveLength(1);
    });

    it('shows a slow payment without a click, also after "Yes, start a new payment"', async () => {
      await fillIn();
      await answer();
      await click('Send now');
      await refuse(onlyPost(), 0);
      await answer();
      await click('Start a new payment');
      await answer();
      await click('Yes, start a new payment');
      expect(text()).toContain('No payments yet.');
      await appears();
      expect(button('Continue')).toBeDefined();
    });

    it('shows a slow payment without a click after leaving the page and coming back', async () => {
      await fillIn();
      await answer();
      await click('Send now');
      await refuse(onlyPost(), 0);
      fixture.destroy();
      expect(loads().every((call) => call.cancelled)).toBe(true);
      fixture = TestBed.createComponent(Payments);
      await settle();
      await answer();
      expect(text()).toContain('No payments yet.');
      await appears();
    });

    it('announces an accepted payment once, also if the list was faster than the answer', async () => {
      await fillIn();
      await answer();
      await click('Send now');
      const post = onlyPost();
      const pending = [transfer('t1', { status: 'PENDING' })];
      document.dispatchEvent(new Event('visibilitychange'));
      await settle();
      await answer(pending);
      expect(page().querySelectorAll('li')).toHaveLength(1);
      expect(news()).toBe('');

      post.flush({ id: 't1', status: 'PENDING' }, { status: 202, statusText: 'Accepted' });
      await settle();
      await answer(pending);
      expect(text()).toContain('SafeSend accepted your payment');
      expect(news()).toBe('');
      await answerNext([transfer('t1')]);
      expect(news()).toContain('Completed.');
    });

    it('announces a payment that the list showed while its result became unclear', async () => {
      await fillIn();
      await answer();
      await click('Send now');
      const post = onlyPost();
      document.dispatchEvent(new Event('visibilitychange'));
      await settle();
      await answer([transfer('t1', { status: 'PENDING' })]);
      await refuse(post, 0);
      expect(news()).toContain('Being processed.');
    });

    it('does not take a double click as the wish to pay again', async () => {
      await fillIn();
      await click('Send now');
      await refuse(onlyPost(), 0);
      await click('Start a new payment');
      button('Yes, start a new payment')!.dispatchEvent(new MouseEvent('click', { detail: 2 }));
      await settle();
      expect(page().querySelector('app-send-money input')).toBeNull();
    });

    it('tells the person to compare all digits if they are not sure', async () => {
      await fillIn();
      expect(text()).toContain('press "Back" and compare all 10 digits');
    });

    it('ends with the page while a payment is being sent', async () => {
      await fillIn();
      await click('Send now');
      const post = onlyPost();
      fixture.destroy();
      expect(post.cancelled).toBe(true);
      await settle();
      expect(server.match(() => true).filter((call) => !call.cancelled)).toHaveLength(0);
    });

    it('sends nothing if the page is left or the login ends while the token is renewed', async () => {
      await fillIn();
      let renewed = (_: boolean) => {};
      keycloak.updateToken.mockReturnValueOnce(new Promise((resolve) => (renewed = resolve)));
      await click('Send now');
      await TestBed.inject(Session).logout();
      renewed(true);
      await settle();
      expect(posts()).toHaveLength(0);
    });

    it('keeps the key when the login could not be renewed', async () => {
      await fillIn();
      keycloak.updateToken.mockRejectedValueOnce(new Error('offline'));
      keycloak.isTokenExpired.mockReturnValueOnce(true);
      const uuid = vi.spyOn(crypto, 'randomUUID');
      await click('Send now');
      expect(posts()).toHaveLength(0);
      expect(text()).toContain('The login could not be renewed');
      await click('Try again');
      expect(key(onlyPost())).toBeTruthy();
      expect(uuid).not.toHaveBeenCalled();
    });

    it('warns before a new payment, refreshes the list, and only then uses a new key', async () => {
      await fillIn();
      await click('Send now');
      const first = onlyPost();
      await refuse(first, 0);
      await answer();

      await click('Start a new payment');
      expect(text()).toContain('may have gone through');
      expect(text()).toContain('the money may move twice');
      expect(loads()).toHaveLength(1);

      await click('Back');
      await click('Try again');
      const second = onlyPost();
      expect(key(second)).toBe(key(first));
      await refuse(second, 0);

      await click('Start a new payment');
      await click('Yes, start a new payment');
      expect(input('Recipient')?.value).toBe('');
      expect(input('Amount')?.value).toBe('');
      await fillIn();
      await click('Send now');
      expect(key(onlyPost())).not.toBe(key(first));
    });

    it('keeps an unclear payment when an update fails or brings other accounts', async () => {
      await fillIn();
      await click('Send now');
      const first = onlyPost();
      await refuse(first, 500);
      await answer([], []);
      await click('Try again');
      const second = onlyPost();
      expect(key(second)).toBe(key(first));
      expect(second.request.body).toEqual(first.request.body);
    });

    it('writes nothing into browser storage', async () => {
      await fillIn();
      await click('Send now');
      await refuse(onlyPost(), 0);
      expect(localStorage.length + sessionStorage.length).toBe(0);
    });
  });

  describe('showing', () => {
    it('loads first, then shows the money as the wallet wrote it', async () => {
      expect(page().querySelector('[role=status]')?.textContent).toContain('Loading');
      await answer([], [{ ...account(1), balance: '9999999999999.99' }]);
      expect(text()).toContain('Available9,900.00 USD');
      expect(text()).toContain('Reserved for open payments100.00 USD');
      expect(text()).toContain('Balance9,999,999,999,999.99 USD');
      expect(text()).toContain('No payments yet.');
      expect(input('From')).toBeUndefined();
    });

    it('lets a customer with several accounts choose', async () => {
      await answer([], [account(1), account(3)]);
      await fillIn();
      expect(page().querySelector('mat-error')?.textContent).toContain('Choose an account');
      const choice = input('From')!;
      choice.value = 'account-3';
      choice.dispatchEvent(new Event('input'));
      choice.dispatchEvent(new Event('change'));
      await settle();
      await click('Continue');
      expect(text()).toContain('from your account ending in 0003');
      await click('Send now');
      expect(onlyPost().request.body).toMatchObject({ senderAccountId: 'account-3' });
    });

    it('says when there is no account', async () => {
      await answer([], []);
      expect(text()).toContain('You have no account yet');
      expect(button('Continue')).toBeUndefined();
    });

    it('describes each payment in words, and says when there are more', async () => {
      await answer(
        [
          transfer('t4', { status: 'PENDING' }),
          transfer('t3', { status: 'IN_REVIEW' }),
          transfer('t2', { status: 'REJECTED' }),
          transfer('t1', { direction: 'RECEIVED', otherAccountNumber: '******0007' }),
        ],
        undefined,
        true,
      );
      const rows = [...page().querySelectorAll('li')].map((item) =>
        item.textContent.replace(/\s+/g, ' ').trim(),
      );
      expect(rows[0]).toMatch(/^Sent to account ending in 0002 100.00 USDBeing processedDec 27, 2026/);
      expect(rows[1]).toContain('Being checked by a person. The money is reserved');
      expect(rows[2]).toContain('Not completed. The money is available again');
      expect(rows[3]).toContain('Received from account ending in 0007');
      expect(rows[3]).toContain('Completed');
      expect(text()).toContain('There are more. Only the newest 4 are shown.');
    });

    it('refreshes the list on request and says when it was loaded', async () => {
      await answer();
      expect(text()).toMatch(/Last loaded at \d+:\d\d:\d\d/);
      await click('Refresh');
      await answer([transfer('t1')]);
      expect(page().querySelectorAll('li')).toHaveLength(1);
      expect(button('Refresh')).toBeDefined();
    });

    it('announces only changes, and each one once', async () => {
      const pending = transfer('t2', { status: 'PENDING' });
      const newest = () => page().querySelector('app-recent-payments .cdk-visually-hidden p');

      await answer([transfer('t1', { status: 'IN_REVIEW' })]);
      expect(news()).toBe('');
      // Sent somewhere else, or without a clear answer: the form did not announce it.
      await answerNext([transfer('t1', { status: 'IN_REVIEW' }), pending]);
      expect(news()).toBe('100.00 USD to the account ending in 0002: Being processed.');
      await answerNext([transfer('t1'), pending]);
      expect(news()).toBe('100.00 USD to the account ending in 0002: Completed.');

      const node = newest();
      await answerNext([transfer('t1'), pending]);
      expect(newest()).toBe(node);

      await answerNext([
        transfer('t1'),
        transfer('t2'),
        transfer('t3', { amount: '5.00', direction: 'RECEIVED' }),
      ]);
      expect(news()).toContain('5.00 USD from the account');
    });

    it('says next to the time when updates have stopped', async () => {
      const note = () => page().querySelector('.loaded [role=status]')?.textContent.trim();
      await answer([transfer('t1', { status: 'IN_REVIEW' })]);
      expect(note()).toBe('');
      const later = Date.now() + 660_000;
      vi.spyOn(Date, 'now').mockReturnValue(later);
      page().querySelector('h1')!.focus();
      fixture.debugElement.injector.get(Updates).update();
      await settle();
      await answer([transfer('t1', { status: 'IN_REVIEW' })]);
      expect(note()).toContain('Updates have stopped');
    });

    it('offers to try again if the first load fails', async () => {
      loads()[0].error(new ProgressEvent('error'));
      await settle();
      expect(page().querySelector('[role=alert]')?.textContent).toContain('No connection');
      await click('Try again');
      expect(document.activeElement?.tagName).toBe('H1');
      await answer();
      expect(page().querySelector('[role=alert]')).toBeNull();
      expect(text()).toContain('Available');
    });

    it('has only one "Try again" when the list and a payment both have a problem', async () => {
      await answer();
      await fillIn();
      await answer();
      await click('Send now');
      const post = onlyPost();
      await refuse(post, 503);
      loads()[0].flush(null, { status: 503, statusText: 'x' });
      await settle();

      expect(page().querySelectorAll('[role=alert]')).toHaveLength(2);
      const names = [...page().querySelectorAll('button')].map((item) => item.textContent.trim());
      expect(names.filter((name) => name === 'Try again')).toHaveLength(1);
      expect(names).toContain('Load the list again');
      await click('Try again');
      expect(key(onlyPost())).toBe(key(post));
    });

    it('keeps the old data and the form when an update fails', async () => {
      await answer([transfer('t1')]);
      await type('Amount', '12');
      document.dispatchEvent(new Event('visibilitychange'));
      await settle();
      loads()[0].flush(null, { status: 503, statusText: 'x' });
      await settle();
      expect(page().querySelector('[role=alert]')?.textContent).toContain('may be out of date');
      expect(page().querySelectorAll('li')).toHaveLength(1);
      expect(input('Amount')?.value).toBe('12');
      await click('Load the list again');
      await answer([transfer('t1')]);
      expect(page().querySelector('[role=alert]')).toBeNull();
    });
  });
});

describe('Payments in the app', () => {
  it('takes everything off the page when the person logs out while sending', async () => {
    const keycloak = new FakeKeycloak().loggedInAs('customer');
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        provideHttpClient(withInterceptors([tokenInterceptor])),
        provideHttpClientTesting(),
        { provide: KEYCLOAK, useFactory: () => keycloak.asKeycloak() },
      ],
    });
    TestBed.runInInjectionContext(registerIcons);
    const session = TestBed.inject(Session);
    await session.start();
    const server = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(App);
    const page = fixture.nativeElement as HTMLElement;
    const settle = () => new Promise((resolve) => setTimeout(resolve, 30));
    const click = async (label: string) => {
      const found = [...page.querySelectorAll('button')].find(
        (item) => item.textContent.trim() === label,
      );
      found!.click();
      await settle();
    };

    await TestBed.inject(Router).navigateByUrl('/payments');
    await settle();
    server.expectOne('/api/transfers').flush({ transfers: [], hasMore: false });
    await settle();
    server.expectOne('/api/accounts').flush({ accounts: [account(1)] });
    await settle();
    const inputs = page.querySelectorAll<HTMLInputElement>('app-send-money input');
    ['1000000002', '100'].forEach((value, index) => {
      inputs[index].value = value;
      inputs[index].dispatchEvent(new Event('input'));
    });
    await click('Continue');
    await click('Send now');
    const post = server.expectOne({ method: 'POST', url: '/api/transfers' });

    await session.logout();
    await settle();
    expect(post.cancelled).toBe(true);
    expect(page.querySelector('app-payments')).toBeNull();
    expect(page.textContent).not.toMatch(/USD|0002|0001/);
    server.verify({ ignoreCancelled: true });
  });
});
