import { provideHttpClient, withInterceptors } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  TestRequest,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from '../../app.routes';
import { KEYCLOAK } from '../../core/keycloak';
import { Session } from '../../core/session';
import { tokenInterceptor } from '../../core/token-interceptor';
import { FakeKeycloak } from '../../../testing/fake-keycloak';

const ID = '33333333-3333-4333-8333-333333333333';
const ME = 'user-1';
const OPEN = {
  id: ID,
  transferId: 'transfer-1',
  senderAccountId: 'sender-1',
  recipientAccountId: 'recipient-1',
  amount: '12000.00',
  currency: 'USD',
  score: 45,
  reasons: ['NEW_RECIPIENT', 'SOME_NEW_RULE'],
  decidedBy: 'NEW',
  status: 'OPEN',
  heldSince: '2026-12-27T08:00:00.123456Z',
  openedAt: '2026-12-27T08:00:01Z',
  resolvedAt: null,
  resolvedBy: null,
  note: null,
};
const APPROVED = {
  ...OPEN,
  status: 'APPROVED',
  resolvedAt: '2026-12-27T09:00:00Z',
  resolvedBy: ME,
  note: 'By phone',
};
const SUMMARY = {
  writtenBy: 'AI',
  whatHappened: 'A first payment of a large amount to this account was held.',
  reasons: [
    { code: 'NEW_RECIPIENT', explanation: 'No earlier payment went to this account.' },
    { code: 'SOME_NEW_RULE', explanation: 'A newer check also fired.' },
  ],
  whatToCheck: ['Ask the sender about the recipient.', 'Compare with earlier payments.'],
  createdAt: '2026-12-28T10:15:30.123456Z',
};
const FROM_AI = 'Written by AI. It can be wrong. You decide.';
const FROM_RULES = 'Put together from the reasons, without AI.';
const NOT_READY = 'The summary is not ready. You can decide without it.';
const NONE = 'There is no summary for this case.';

describe('CasePage', () => {
  let server: HttpTestingController;
  let harness: RouterTestingHarness;
  let keycloak: FakeKeycloak;

  const page = () => harness.fixture.nativeElement as HTMLElement;
  const dialog = () => document.querySelector('mat-dialog-container');
  const note = () => page().querySelector('textarea');
  const alert = () => page().querySelector('[role=alert]')?.textContent;
  const button = (name: string, within: ParentNode = page()) =>
    [...within.querySelectorAll('button')].find((item) => item.textContent?.trim() === name);

  const section = (title: string) =>
    [...page().querySelectorAll('section')].find(
      (item) => item.querySelector('h2')?.textContent?.trim() === title,
    );
  const texts = (within: ParentNode, selector: string) =>
    [...within.querySelectorAll(selector)].map((item) =>
      item.textContent?.replace(/\s+/g, ' ').trim(),
    );

  /** Waits for exactly one call, and leaves its answer to the test. */
  const call = async (method: 'GET' | 'POST'): Promise<TestRequest> => {
    let found: TestRequest | undefined;
    await vi.waitFor(() => (found = server.expectOne((request) => request.method === method)));
    return found!;
  };
  const answerRead = async (found: object = OPEN) => {
    (await call('GET')).flush(found);
    await harness.fixture.whenStable();
  };
  const fail = async (request: TestRequest, status: number, body: object | null = null) => {
    if (status === 0) request.error(new ProgressEvent('error'));
    else request.flush(body, { status, statusText: 'x' });
    await vi.waitFor(() => expect(page().textContent).not.toContain('Sending your decision'));
  };
  const write = async (text: string) => {
    note()!.value = text;
    note()!.dispatchEvent(new Event('input'));
    await harness.fixture.whenStable();
  };
  const click = async (name: string, within?: ParentNode) => {
    const found = button(name, within);
    expect(found, name).toBeDefined();
    found!.click();
  };
  const choose = async (decision: 'Approve' | 'Reject') => {
    await click(`${decision}...`);
    await vi.waitFor(() => expect(dialog()?.textContent).toContain('final'));
  };
  /** Up to the sent request. */
  const decide = async (decision: 'Approve' | 'Reject' = 'Approve', text = ' By phone ') => {
    await write(text);
    await choose(decision);
    await click(`${decision} payment`, dialog()!);
    return call('POST');
  };

  beforeEach(async () => {
    keycloak = new FakeKeycloak().loggedInAs('analyst');
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        provideHttpClient(withInterceptors([tokenInterceptor])),
        provideHttpClientTesting(),
        { provide: KEYCLOAK, useFactory: () => keycloak.asKeycloak() },
      ],
    });
    await TestBed.inject(Session).start();
    server = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
    document.body.append(page());
    await harness.navigateByUrl(`/cases/${ID}`);
  });

  // No test may cause a call that it does not expect: each one is in the audit log.
  afterEach(() => {
    server.verify();
    page().remove();
  });

  describe('details', () => {
    it('shows everything, after loading once', async () => {
      expect(page().textContent).toContain('This is recorded in the audit log');
      await answerRead();

      for (const text of [
        '12,000.00 USD',
        '45',
        'has never paid this account',
        'Some new rule (SOME_NEW_RULE)',
        'The new rules',
        ID,
        'transfer-1',
        'sender-1',
        'recipient-1',
      ]) {
        expect(page().textContent).toContain(text);
      }
      expect(page().textContent).toMatch(/27 Dec 2026, \d\d:00:00 (GMT|UTC)/);
      expect(page().textContent).toContain('It is recorded in the audit log that you opened');
    });

    it('shows a decided case without buttons', async () => {
      await answerRead({ ...APPROVED, score: null, decidedBy: 'OLD', resolvedBy: 'someone' });

      expect(page().textContent).toContain('By phone');
      expect(page().textContent).toContain('Approved');
      expect(page().textContent).toContain('someone');
      expect(page().textContent).toContain('the old rule has no score');
      expect(page().textContent).not.toContain('You,');
      expect(note()).toBeNull();
      expect(page().querySelector('button')).toBeNull();
    });

    it('says that a case does not exist', async () => {
      await fail(await call('GET'), 404);
      await vi.waitFor(() => expect(alert()).toContain('does not exist'));
      expect(page().querySelector('a')?.getAttribute('href')).toBe('/cases');
      expect(page().querySelector('button')).toBeNull();
    });

    it('asks nobody about an address that cannot be a case', async () => {
      await answerRead();
      await harness.navigateByUrl('/terms');
      server.expectOne('/legal/terms.md');
      await harness.navigateByUrl('/cases/123');
      await vi.waitFor(() => expect(alert()).toContain('does not exist'));
    });

    it('loads again only when asked, after a failure', async () => {
      await fail(await call('GET'), 503);
      await vi.waitFor(() => expect(alert()).toContain('not ready'));
      await click('Try again');
      await answerRead();
      expect(note()).not.toBeNull();
    });
  });

  describe('summary', () => {
    const summary = () => section('Summary')!;

    it('labels a summary by AI before its text, and keeps the rules that fired', async () => {
      await answerRead({ ...OPEN, summary: SUMMARY });

      const all = summary().textContent!;
      expect(all).toContain(FROM_AI);
      expect(all).not.toContain('without AI');
      expect(all.indexOf(FROM_AI)).toBeLessThan(all.indexOf(SUMMARY.whatHappened));
      expect(all).toContain(SUMMARY.whatHappened);
      expect(texts(summary(), 'h2, h3')).toEqual([
        'Summary',
        'What happened',
        'The rules, explained',
        'What to check',
      ]);
      const lists = summary().querySelectorAll('ul');
      expect(texts(lists[0], 'li strong')).toEqual([
        'The sender has never paid this account before',
        'Some new rule (SOME_NEW_RULE)',
      ]);
      expect(texts(lists[0], 'li div')).toEqual(SUMMARY.reasons.map((reason) => reason.explanation));
      expect(texts(lists[1], 'li')).toEqual(SUMMARY.whatToCheck);
      expect(texts(section('Why it is held')!, 'li')).toEqual([
        'The sender has never paid this account before',
        'Some new rule (SOME_NEW_RULE)',
      ]);
    });

    it('says that a summary by the rules was made without AI', async () => {
      await answerRead({ ...OPEN, summary: { ...SUMMARY, writtenBy: 'RULES' } });
      expect(summary().textContent).toContain(FROM_RULES);
      expect(summary().textContent).not.toContain('Written by AI');
      expect(summary().textContent).toContain(SUMMARY.whatHappened);
    });

    it.each(['SOMETHING_NEW', 'rules', ''])(
      'treats the unknown writer "%s" like AI',
      async (writtenBy) => {
        await answerRead({ ...OPEN, summary: { ...SUMMARY, writtenBy } });
        expect(summary().textContent).toContain(FROM_AI);
        expect(summary().textContent).not.toContain('without AI');
      },
    );

    it('leaves out a part that has nothing in it', async () => {
      await answerRead({ ...OPEN, summary: { ...SUMMARY, reasons: [], whatToCheck: [] } });
      expect(texts(summary(), 'h2, h3')).toEqual(['Summary', 'What happened']);
      expect(summary().querySelector('ul')).toBeNull();
    });

    it.each([
      ['null', { ...OPEN, summary: null }],
      ['missing', OPEN],
    ])('says that it is not ready when it is %s, and asks only once', async (_, found) => {
      await answerRead(found);
      expect(summary().textContent).toContain(NOT_READY);
      expect(summary().textContent).not.toContain('AI');
      expect(section('Why it is held')!.textContent).toContain('has never paid this account');
      // server.verify() after each test proves that nothing asks again.
    });

    it.each([
      ['Approve', 'APPROVE'],
      ['Reject', 'REJECT'],
    ] as const)('can %s without a summary', async (button_, decision) => {
      await answerRead({ ...OPEN, summary: null });
      const request = await decide(button_);
      expect(request.request.body).toEqual({ decision, note: 'By phone' });
    });

    it.each([
      ['null', { ...SUMMARY, reasons: null, whatToCheck: null }],
      [
        'missing',
        { writtenBy: 'AI', whatHappened: SUMMARY.whatHappened, createdAt: SUMMARY.createdAt },
      ],
    ])('takes a %s list as empty, and can still approve', async (_, broken) => {
      await answerRead({ ...OPEN, summary: broken });

      expect(texts(summary(), 'h2, h3')).toEqual(['Summary', 'What happened']);
      expect(summary().querySelector('ul')).toBeNull();
      const request = await decide();
      expect(request.request.body).toEqual({ decision: 'APPROVE', note: 'By phone' });
    });

    it('still shows the summary after a decision', async () => {
      await answerRead({ ...OPEN, summary: SUMMARY });
      (await decide()).flush({ ...APPROVED, summary: SUMMARY });
      await harness.fixture.whenStable();

      expect(page().querySelector('.outcome')?.textContent).toContain('Your decision is saved');
      expect(summary().textContent).toContain(SUMMARY.whatHappened);
      expect(summary().textContent).toContain(FROM_AI);
      expect(summary().textContent).not.toContain(NONE);
    });

    it('shows the summary of a decided case', async () => {
      await answerRead({ ...APPROVED, summary: SUMMARY });
      expect(summary().textContent).toContain(SUMMARY.whatHappened);
      expect(summary().textContent).toContain(FROM_AI);
    });

    it('does not offer a decision about a decided case without one', async () => {
      await answerRead(APPROVED);
      expect(summary().textContent).toContain(NONE);
      expect(summary().textContent).not.toContain('You can decide');
    });

    it('stops saying "you can decide" once somebody else has decided', async () => {
      await answerRead();
      await fail(await decide(), 409);
      await fail(await call('GET'), 503);
      await vi.waitFor(() => expect(summary().textContent).toContain(NONE));
      expect(summary().textContent).not.toContain('You can decide');
    });

    it('shows HTML in every text as text', async () => {
      const html = (name: string) => `<img src=x onerror="alert('${name}')"><b>${name}</b>`;
      await answerRead({
        ...OPEN,
        summary: {
          ...SUMMARY,
          writtenBy: html('writer'),
          whatHappened: html('happened'),
          reasons: [{ code: '<i>CODE</i>', explanation: html('explanation') }],
          whatToCheck: [html('check')],
        },
      });

      for (const text of [html('happened'), html('explanation'), html('check'), '<i>code</i>']) {
        expect(summary().textContent).toContain(text);
      }
      expect(summary().querySelector('img, b, i, script')).toBeNull();
      expect(summary().textContent).toContain(FROM_AI);
    });

    it('shows the longest texts in full', async () => {
      const long = {
        ...SUMMARY,
        whatHappened: 'a'.repeat(600),
        reasons: Array.from({ length: 10 }, (_, i) => ({
          code: `RULE_${i}`,
          explanation: `${i}`.repeat(300),
        })),
        whatToCheck: ['x'.repeat(200), 'y'.repeat(200), 'z'.repeat(200)],
      };
      await answerRead({ ...OPEN, summary: long });

      for (const text of [
        long.whatHappened,
        ...long.reasons.map((reason) => reason.explanation),
        ...long.whatToCheck,
      ]) {
        expect(summary().textContent).toContain(text);
      }
    });

    it('is gone after a logout in another tab', async () => {
      await answerRead({ ...OPEN, summary: SUMMARY });
      expect(document.body.textContent).toContain(SUMMARY.whatHappened);
      const otherTab = new BroadcastChannel('safesend-login');
      otherTab.postMessage('logout');
      await vi.waitFor(() => expect(TestBed.inject(Router).url).toBe('/'));
      otherTab.close();
      expect(document.body.textContent).not.toContain(SUMMARY.whatHappened);
      expect(document.body.textContent).not.toContain('No earlier payment');
      expect(document.body.textContent).not.toContain('Ask the sender');
    });
  });

  describe('before sending', () => {
    beforeEach(() => answerRead());

    it('needs a note', async () => {
      await write('  \n ');
      await click('Approve...');
      await vi.waitFor(() => expect(page().textContent).toContain('Write a note first'));
      await vi.waitFor(() => expect(document.activeElement).toBe(note()));
      expect(dialog()).toBeNull();
    });

    it('counts like the service, and stops at 500', async () => {
      await write(` ${'\u{1F600}'.repeat(500)} `);
      expect(page().querySelector('#length')?.textContent).toContain('500 of 500');
      await write('a'.repeat(503));
      expect(page().querySelector('#length')?.textContent).toContain('3 too many');
      await click('Reject...');
      await vi.waitFor(() => expect(page().textContent).toContain('more than 500'));
      expect(dialog()).toBeNull();
    });

    it.each([
      ['Approve', '12,000.00 USD will be sent to the recipient'],
      ['Reject', '12,000.00 USD will not be sent. The money is released to the sender'],
    ] as const)('asks before "%s", and a no sends nothing', async (decision, text) => {
      await write('By phone');
      await choose(decision);
      expect(dialog()?.textContent).toContain(`${decision} this payment?`);
      expect(dialog()?.textContent).toContain(text);
      await vi.waitFor(() => expect(document.activeElement?.textContent?.trim()).toBe('Cancel'));

      await click('Cancel', dialog()!);
      await vi.waitFor(() => expect(dialog()).toBeNull());
      expect(note()?.value).toBe('By phone');
    });

    it('does not take the second click of a double click as a yes', async () => {
      await write('By phone');
      await choose('Approve');
      const yes = button('Approve payment', dialog()!)!;
      yes.dispatchEvent(new MouseEvent('click', { detail: 2 }));
      await new Promise((resolve) => setTimeout(resolve, 20));
      expect(dialog()).not.toBeNull();
    });
  });

  describe('sending', () => {
    beforeEach(() => answerRead());

    it('sends once, however often somebody clicks', async () => {
      await write(' By phone ');
      button('Approve...')!.click();
      button('Reject...')!.click();
      await vi.waitFor(() => expect(button('Approve payment', dialog()!)).toBeDefined());
      const yes = button('Approve payment', dialog()!)!;
      yes.click();
      yes.click();

      const request = await call('POST');
      expect(request.request.url).toBe(`/api/cases/${ID}/resolve`);
      expect(request.request.body).toEqual({ decision: 'APPROVE', note: 'By phone' });
      expect(note()?.readOnly).toBe(true);
      expect(button('Approve...')).toBeUndefined();

      request.flush(APPROVED);
      await harness.fixture.whenStable();
      expect(page().querySelector('.outcome')?.textContent).toContain('Your decision is saved');
      expect(page().textContent).toContain('You,');
      expect(note()).toBeNull();
      await vi.waitFor(() =>
        expect(document.activeElement).toBe(page().querySelector('section.state')),
      );
    });

    it('goes back to a list that is loaded again, without a question', async () => {
      (await decide()).flush(APPROVED);
      await harness.fixture.whenStable();
      page().querySelector<HTMLAnchorElement>('section a')!.click();
      const list = await call('GET');
      expect(list.request.urlWithParams).toBe('/api/cases?status=OPEN');
      expect(dialog()).toBeNull();
    });

    it('shows next to the note why it was refused, and keeps the text', async () => {
      const refusal = {
        detail: 'The request is not valid',
        errors: ['note must not hold a number with 10 digits'],
      };
      await fail(await decide('Reject', 'Account 1000 000 002'), 400, refusal);

      await vi.waitFor(() =>
        expect(page().querySelector('mat-error')?.textContent).toBe(
          'The note must not hold a number with 10 digits.',
        ),
      );
      expect(note()?.value).toBe('Account 1000 000 002');
      expect(note()?.readOnly).toBe(false);
      await vi.waitFor(() => expect(document.activeElement).toBe(note()));

      await write('Not the customer');
      expect(page().querySelector('mat-error')).toBeNull();
      const second = await decide('Reject', 'Not the customer');
      expect(second.request.body).toEqual({ decision: 'REJECT', note: 'Not the customer' });
    });

    it('lets the person go on after a clear refusal', async () => {
      await fail(await decide(), 403, { detail: 'Your role does not allow this' });
      await vi.waitFor(() => expect(alert()).toContain('Your role does not allow this'));
      expect(note()?.readOnly).toBe(false);
      expect(button('Reject...')).toBeDefined();
    });
  });

  describe('an unclear result', () => {
    beforeEach(() => answerRead());

    it.each([0, 429, 500, 502, 503, 504])(
      'after status %i locks the decision and sends the same again',
      async (status) => {
        const first = await decide();
        await fail(first, status);
        await vi.waitFor(() => expect(alert()).toContain('We do not know whether'));
        expect(alert()).not.toContain('Check that first');
        expect(note()?.readOnly).toBe(true);
        expect(note()?.value).toBe(' By phone ');
        expect(button('Approve...')).toBeUndefined();
        expect(button('Reject...')).toBeUndefined();

        const retry = button('Try again')!;
        retry.click();
        retry.click();
        const second = await call('POST');
        expect(second.request.body).toEqual(first.request.body);
        second.flush(APPROVED);
        await harness.fixture.whenStable();
        expect(page().querySelector('.outcome')?.textContent).toContain('Your decision is saved');
      },
    );

    it('is also locked when the login could not be renewed', async () => {
      await write('By phone');
      await choose('Approve');
      keycloak.updateToken.mockRejectedValue(new Error('offline'));
      keycloak.isTokenExpired.mockReturnValue(true);
      await click('Approve payment', dialog()!);
      await vi.waitFor(() => expect(alert()).toContain('login could not be renewed'));
      expect(note()?.readOnly).toBe(true);

      keycloak.updateToken.mockResolvedValue(true);
      await click('Try again');
      expect((await call('POST')).request.body).toEqual({ decision: 'APPROVE', note: 'By phone' });
    });

    it('stays locked when a second try is refused for another reason', async () => {
      await fail(await decide(), 504);
      await vi.waitFor(() => expect(button('Try again')).toBeDefined());
      await click('Try again');
      await fail(await call('POST'), 403, { detail: 'Your role does not allow this' });
      await vi.waitFor(() => expect(button('Try again')).toBeDefined());
      expect(note()?.readOnly).toBe(true);
    });

    it('loads the case once for a double click', async () => {
      await fail(await decide(), 504);
      await vi.waitFor(() => expect(button('Load the case again')).toBeDefined());
      const again = button('Load the case again')!;
      again.click();
      again.click();
      await answerRead();
      expect(page().textContent).toContain('The case was still open on');
    });

    it('can be cleared up by loading the case', async () => {
      await fail(await decide(), 504);
      await vi.waitFor(() => expect(button('Load the case again')).toBeDefined());
      await click('Load the case again');
      await answerRead();
      expect(page().textContent).toContain('The case was still open on');
      expect(note()?.readOnly).toBe(true);

      await click('Load the case again');
      await fail(await call('GET'), 503);
      await vi.waitFor(() => expect(page().textContent).toContain('not ready right now'));
      expect(button('Try again')).toBeDefined();

      await click('Load the case again');
      await answerRead(APPROVED);
      expect(page().querySelector('.outcome')?.textContent).toContain('Your decision is saved');
    });
  });

  describe('a case that is already decided', () => {
    beforeEach(() => answerRead());

    it('says that somebody else was faster', async () => {
      await fail(await decide(), 409, { code: 'ALREADY_RESOLVED' });
      await answerRead({ ...APPROVED, status: 'REJECTED', resolvedBy: 'user-2', note: 'Fraud' });

      expect(page().querySelector('.outcome')?.textContent).toContain('Someone else');
      for (const text of ['Rejected', 'user-2', 'Fraud', '27 Dec 2026']) {
        expect(page().querySelector('.state')?.textContent).toContain(text);
      }
      expect(note()).toBeNull();
    });

    it('says that it was this person, with another decision', async () => {
      await fail(await decide('Reject'), 409);
      await answerRead(APPROVED);
      expect(page().querySelector('.outcome')?.textContent).toContain('You had already decided');
      expect(page().querySelector('.state')?.textContent).toContain('You,');
    });

    it('offers no decision when it cannot be loaded', async () => {
      await fail(await decide(), 409);
      await fail(await call('GET'), 503);
      await vi.waitFor(() => expect(alert()).toContain('not ready'));
      expect(page().textContent).toContain('already decided, so your decision was not saved');
      expect(note()).toBeNull();

      await click('Try again');
      await answerRead(APPROVED);
      expect(alert()).toBeUndefined();
    });
  });

  describe('leaving', () => {
    const url = () => TestBed.inject(Router).url;
    beforeEach(() => answerRead());

    it('asks nothing without a note', async () => {
      await harness.navigateByUrl('/cases');
      expect(url()).toBe('/cases');
      await call('GET');
    });

    it('asks before a note is lost', async () => {
      await write('By phone');
      page().querySelector('a')!.click();
      await vi.waitFor(() => expect(dialog()?.textContent).toContain('your note will be lost'));
      await click('Stay', dialog()!);
      await vi.waitFor(() => expect(dialog()).toBeNull());
      expect(url()).toBe(`/cases/${ID}`);
      expect(note()?.value).toBe('By phone');

      page().querySelector('a')!.click();
      await vi.waitFor(() => expect(dialog()).not.toBeNull());
      await click('Leave', dialog()!);
      await vi.waitFor(() => expect(url()).toBe('/cases'));
      await call('GET');
      expect(document.body.textContent).not.toContain('By phone');
    });

    it('takes nothing along to another case', async () => {
      const other = ID.replaceAll('3', '4');
      await write('By phone');
      const leaving = harness.navigateByUrl(`/cases/${other}`);
      await vi.waitFor(() => expect(button('Leave', dialog() ?? document)).toBeDefined());
      await click('Leave', dialog()!);
      await leaving;
      const read = await call('GET');
      expect(read.request.url).toBe(`/api/cases/${other}`);
      read.flush({ ...OPEN, id: other });
      await harness.fixture.whenStable();
      expect(note()?.value).toBe('');
      expect((await decide('Reject', 'New')).request.url).toBe(`/api/cases/${other}/resolve`);
    });

    it('takes the question away when the answer arrives', async () => {
      const request = await decide();
      page().querySelector('a')!.click();
      await vi.waitFor(() => expect(dialog()?.textContent).toContain('do not know yet'));
      request.flush(APPROVED);
      await vi.waitFor(() => expect(dialog()).toBeNull());
      await harness.fixture.whenStable();
      expect(page().querySelector('.outcome')).not.toBeNull();
      expect(url()).toBe(`/cases/${ID}`);
    });

    it('never holds up a logout in another tab, and closes the dialog', async () => {
      await write('By phone');
      await choose('Approve');
      const otherTab = new BroadcastChannel('safesend-login');
      otherTab.postMessage('logout');
      await vi.waitFor(() => expect(url()).toBe('/'));
      otherTab.close();
      await vi.waitFor(() => expect(dialog()).toBeNull());
      expect(page().querySelector('app-case-page')).toBeNull();
      expect(document.body.textContent).not.toContain('12,000.00');
    });
  });
});
