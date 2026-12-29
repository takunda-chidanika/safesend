import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from '../../app.routes';
import { KEYCLOAK } from '../../core/keycloak';
import { Session } from '../../core/session';
import { tokenInterceptor } from '../../core/token-interceptor';
import { FakeKeycloak } from '../../../testing/fake-keycloak';
import { OpenProblems } from './open-problems';

const LIST = '/api/set-aside-events';
const A = '11111111-3333-4333-8333-333333333333';
const B = '22222222-3333-4333-8333-333333333333';
const REPLAY = `${LIST}/${A}/replay`;
const row = (id: string, more = {}) => ({
  id,
  service: 'WALLET',
  position: 'transfer.scored/3/17',
  reason: 'UNREADABLE_EVENT',
  setAsideAt: '2026-12-27T08:00:00.123Z',
  status: 'OPEN',
  ...more,
});

describe('Problems', () => {
  let server: HttpTestingController;
  let harness: RouterTestingHarness;
  const page = () => harness.routeNativeElement as HTMLElement;
  const lines = () => [...page().querySelectorAll<HTMLElement>('li')];
  const button = (name: string) =>
    [...page().querySelectorAll('button')].find((item) => item.textContent?.trim() === name);
  const result = () => lines()[0].querySelector('[role=status]')?.textContent?.trim();
  const count = () => TestBed.inject(OpenProblems).count();

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        // With it, as in the app: every call first waits for a token.
        provideHttpClient(withInterceptors([tokenInterceptor])),
        provideHttpClientTesting(),
        {
          provide: KEYCLOAK,
          useFactory: () => new FakeKeycloak().loggedInAs('analyst').asKeycloak(),
        },
      ],
    });
    await TestBed.inject(Session).start();
    server = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/problems');
    document.body.append(harness.fixture.nativeElement);
    await vi.waitFor(() => expect(page().textContent).toContain('Loading the problems'));
  });

  afterEach(() => {
    harness.fixture.nativeElement.remove();
    server.verify();
  });

  const settle = () => harness.fixture.whenStable();
  const listCall = () => vi.waitFor(() => server.expectOne(LIST));
  const answer = async (events: object[], hasMore = false, openCount = events.length) => {
    (await listCall()).flush({ events, openCount, hasMore });
    await settle();
  };
  const click = async (name: string) => {
    button(name)?.click();
    // Not whenStable, which would wait for the answer of a call that the click started.
    harness.detectChanges();
  };
  /** Sends the first event and returns the call, which has no answer yet. */
  const send = async () => {
    await click('Send again');
    button('Yes, send again')?.click();
    const call = await vi.waitFor(() => server.expectOne(REPLAY));
    harness.detectChanges();
    return call;
  };

  it('shows the events in plain words, and gives the number to the menu', async () => {
    await answer(
      [row(A), row(B, { service: 'LEDGER', reason: 'TOO_LARGE', status: 'SENT' })],
      false,
      1,
    );

    const [first, second] = lines();
    for (const text of ['The wallet could not read an event', 'Open', 'transfer.scored/3/17']) {
      expect(first.textContent).toContain(text);
    }
    expect(first.textContent).toContain('2026');
    expect(second.textContent).toContain('Ledger (LEDGER) set an event aside: Too large');
    expect(second.textContent).toContain('Sent again');
    expect(second.querySelector('button')).toBeNull();
    expect(page().textContent).not.toContain('There are more');
    expect(count()).toBe(1);
  });

  it.each(['SENDING', 'SENT', 'ON_HOLD'])('has no button for the state %s', async (status) => {
    await answer([row(A, { status })]);
    expect(lines()[0].querySelector('button')).toBeNull();
  });

  it('says that there are none', async () => {
    await answer([]);
    expect(page().textContent).toContain('Nothing was set aside');
    expect(page().querySelector('ul')).toBeNull();
  });

  it('says that there are more', async () => {
    await answer([row(A), row(B)], true, 70);
    expect(page().querySelector('.more')?.textContent).toContain('These are the first 2');
    expect(count()).toBe(70);
  });

  it('says what is wrong, and tries again', async () => {
    (await listCall()).flush('<html>', { status: 503, statusText: 'No' });
    await settle();
    expect(page().querySelector('[role=alert]')?.textContent).toContain('not ready');

    await click('Try again');
    await answer([row(A)]);
    expect(page().querySelector('[role=alert]')).toBeNull();
    expect(lines()).toHaveLength(1);
  });

  it('shows an error for an answer that is not the list', async () => {
    (await listCall()).flush({ events: 'none' });
    await settle();
    expect(page().querySelector('[role=alert]')?.textContent).toContain('Something went wrong');
  });

  it('asks in the page first, and sends nothing on Cancel or Escape', async () => {
    await answer([row(A)]);
    await click('Send again');
    expect(lines()[0].textContent).toContain(
      'Was the cause repaired? If not, the event comes back as a new line.',
    );
    await vi.waitFor(() => expect(document.activeElement?.textContent?.trim()).toBe('Cancel'));

    await click('Cancel');
    await vi.waitFor(() => expect(document.activeElement?.textContent?.trim()).toBe('Send again'));

    await click('Send again');
    button('Cancel')?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    await settle();
    expect(button('Yes, send again')).toBeUndefined();
    server.expectNone(REPLAY);
  });

  it('sends once for a double click, shows the result in the line and refreshes the number', async () => {
    await answer([row(A)]);
    await click('Send again');
    const yes = button('Yes, send again');
    yes?.click();
    yes?.click();
    const call = await vi.waitFor(() => server.expectOne(REPLAY));
    harness.detectChanges();
    expect(result()).toBe('Sending...');
    expect(button('Send again')).toBeUndefined();
    await vi.waitFor(() => expect(document.activeElement?.getAttribute('role')).toBe('status'));

    call.flush(row(A, { status: 'SENDING' }), { status: 202, statusText: 'Accepted' });
    await answer([row(A, { status: 'SENDING' })], false, 0);

    expect(result()).toContain('SafeSend is sending it now');
    expect(lines()[0].textContent).toContain('Being sent');
    expect(button('Send again')).toBeUndefined();
    expect(count()).toBe(0);
  });

  it('keeps the line as it was when only the number is refreshed', async () => {
    await answer([row(A)]);
    (await send()).flush(row(A, { status: 'SENT' }));
    await answer([], false, 0);

    expect(result()).toBe('It was sent again.');
    expect(lines()[0].textContent).toContain('Sent again');
  });

  it.each<[number, string]>([
    [404, 'no longer knows this event'],
    [403, 'Not for you.'],
    [0, 'do not know whether it will be sent'],
    [500, 'do not know whether it will be sent'],
    [504, 'do not know whether it will be sent'],
  ])('says after a %i that "%s", and allows another try', async (status, text) => {
    await answer([row(A)]);
    const call = await send();
    if (status === 0) call.error(new ProgressEvent('error'));
    else call.flush({ detail: 'Not for you' }, { status, statusText: 'No' });
    await answer([row(A)]);

    expect(result()).toContain(text);
    expect(lines()[0].querySelector('.error-banner')).not.toBeNull();
    (await send()).flush(row(A, { status: 'SENDING' }));
    await answer([row(A)]);
    expect(result()).toContain('SafeSend is sending it now');
  });

  it('forgets the results when the list is loaded again', async () => {
    await answer([row(A)]);
    (await send()).flush(row(A, { status: 'SENDING' }));
    await answer([row(A)]);

    await click('Refresh');
    await answer([row(A, { status: 'SENT' })], false, 0);
    expect(result()).toBe('');
    expect(lines()[0].textContent).toContain('Sent again');
  });

  it('cannot load the list again while a line is being sent', async () => {
    await answer([row(A)]);
    const call = await send();
    expect(button('Refresh')?.disabled).toBe(true);

    call.flush(row(A, { status: 'SENDING' }));
    await answer([row(A)]);
    expect(button('Refresh')?.disabled).toBe(false);
  });

  /** The list is asked for, and then the event is sent before its answer is there. */
  const sendDuringLoad = async () => {
    await answer([row(A)]);
    await click('Refresh');
    const old = await listCall();
    (await send()).flush(row(A, { status: 'SENDING' }));
    const number = await listCall();
    return { old, number };
  };

  const stillSent = async () => {
    await settle();
    expect(result()).toContain('SafeSend is sending it now');
    expect(lines()[0].textContent).toContain('Being sent');
    expect(button('Send again')).toBeUndefined();
    expect(page().querySelector('app-loading')).toBeNull();
    expect(count()).toBe(0);
  };

  it('ignores a list that was asked for before the result, and keeps the newer number', async () => {
    const { old, number } = await sendDuringLoad();
    old.flush({ events: [row(A)], openCount: 1, hasMore: false });
    expect(number.cancelled).toBe(false);
    number.flush({ events: [], openCount: 0, hasMore: false });

    await stillSent();
  });

  it('ignores the failure of such a list too', async () => {
    const { old, number } = await sendDuringLoad();
    number.flush({ events: [], openCount: 0, hasMore: false });
    old.flush(null, { status: 503, statusText: 'No' });

    await stillSent();
    expect(page().querySelector('[role=alert]')).toBeNull();
  });

  it('sends the event although the page is left while the token is refreshed', async () => {
    await answer([row(A)]);
    let refreshed = (_changed: boolean): void => undefined;
    const keycloak = TestBed.inject(KEYCLOAK) as unknown as FakeKeycloak;
    keycloak.updateToken.mockReturnValueOnce(new Promise((resolve) => (refreshed = resolve)));
    await click('Send again');
    await click('Yes, send again');

    void TestBed.inject(Router).navigateByUrl('/cases');
    const cases = await vi.waitFor(() => server.expectOne('/api/cases?status=OPEN'));
    harness.detectChanges();
    server.expectNone(REPLAY);
    refreshed(false);

    const call = await vi.waitFor(() => server.expectOne(REPLAY));
    expect(call.cancelled).toBe(false);
    call.flush(row(A, { status: 'SENDING' }));
    // The number in the menu still follows.
    (await listCall()).flush({
      events: [],
      openCount: 0,
      hasMore: false,
    });
    cases.flush({ cases: [], hasMore: false });
    expect(count()).toBe(0);
  });

  it('keeps the list when an older load fails while the event is still being sent', async () => {
    await answer([row(A)]);
    await click('Refresh');
    const old = await listCall();
    const call = await send();
    old.flush(null, { status: 503, statusText: 'No' });
    harness.detectChanges();

    expect(page().querySelector('[role=alert]')).toBeNull();
    expect(result()).toBe('Sending...');
    call.flush(row(A, { status: 'SENDING' }));
    await answer([row(A)]);
    expect(result()).toContain('SafeSend is sending it now');
  });

  const goTo = async (url: string) => {
    void TestBed.inject(Router).navigateByUrl(url);
    await vi.waitFor(() => expect(TestBed.inject(Router).url).toBe(url));
    harness.detectChanges();
  };

  it.each(['arrives', 'fails'])(
    'asks again when the list of a page that was left and opened again %s late',
    async (outcome) => {
      await answer([row(A)]);
      const call = await send();
      await goTo('/cases');
      (await vi.waitFor(() => server.expectOne('/api/cases?status=OPEN'))).flush({
        cases: [],
        hasMore: false,
      });
      await goTo('/problems');
      const old = await listCall();

      call.flush(row(A, { status: 'SENDING' }));
      const number = await listCall();
      number.flush({ events: [], openCount: 0, hasMore: false });
      if (outcome === 'fails') old.flush(null, { status: 503, statusText: 'No' });
      else old.flush({ events: [row(A)], openCount: 1, hasMore: false });
      await answer([row(A, { status: 'SENDING' })], false, 0);

      expect(lines()[0].textContent).toContain('Being sent');
      expect(button('Send again')).toBeUndefined();
      expect(page().querySelector('[role=alert]')).toBeNull();
      expect(count()).toBe(0);
    },
  );
});
