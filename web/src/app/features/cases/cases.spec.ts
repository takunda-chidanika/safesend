import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from '../../app.routes';
import { KEYCLOAK } from '../../core/keycloak';
import { Session } from '../../core/session';
import { FakeKeycloak } from '../../../testing/fake-keycloak';

const LIST = '/api/cases?status=OPEN';
const row = (id: string, more = {}) => ({
  id,
  amount: '12000.00',
  currency: 'USD',
  score: 45,
  reasons: ['HIGH_VELOCITY', 'SOME_NEW_RULE'],
  status: 'OPEN',
  heldSince: new Date(Date.now() - 125 * 60_000).toISOString(),
  openedAt: new Date().toISOString(),
  ...more,
});

describe('Cases', () => {
  let server: HttpTestingController;
  let harness: RouterTestingHarness;
  const page = () => harness.routeNativeElement as HTMLElement;
  const refresh = () => page().querySelector('button');

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        provideHttpClient(),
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
    await harness.navigateByUrl('/cases');
    await vi.waitFor(() => expect(page().textContent).toContain('Loading the open cases'));
  });

  // Above all: the list has read no case, because that would be written to the audit log.
  afterEach(() => server.verify());

  const answer = async (cases: object[], hasMore = false) => {
    server.expectOne(LIST).flush({ cases, hasMore });
    await harness.fixture.whenStable();
  };

  it('shows the cases in the order of the service', async () => {
    await answer([row('b'), row('a', { score: null, amount: '5000.00' })]);

    const rows = [...page().querySelectorAll('tbody tr')];
    expect(rows.map((item) => item.querySelector('a')?.getAttribute('href'))).toEqual([
      '/cases/b',
      '/cases/a',
    ]);
    for (const text of [
      '12,000.00 USD',
      '45',
      'Unusually many payments',
      'Some new rule (SOME_NEW_RULE)',
      '2 hours 5 minutes',
    ]) {
      expect(rows[0].textContent).toContain(text);
    }
    expect(rows[1].textContent).toContain('None, old rule');
    expect(page().textContent).not.toContain('There are more cases');
    expect(page().textContent).toContain('recorded in the audit log');
  });

  it('gives each link a name of its own, and opens nothing on hover or focus', async () => {
    await answer([row('a')]);
    const link = page().querySelector('tbody a');
    expect(link?.getAttribute('aria-label')).toBe(
      'Open case: 12,000.00 USD, held for 2 hours 5 minutes',
    );
    for (const type of ['mouseenter', 'mouseover', 'focus']) link?.dispatchEvent(new Event(type));
    await harness.fixture.whenStable();
  });

  it('says that there are more cases', async () => {
    await answer([row('a'), row('b')], true);
    expect(page().querySelector('.more')?.textContent).toContain('These are the 2 ');
  });

  it('says that there are none', async () => {
    await answer([]);
    expect(page().textContent).toContain('No payment is waiting');
    expect(page().querySelector('table')).toBeNull();
  });

  it('loads again only with the button, once for a double click', async () => {
    await answer([row('a')]);
    expect(page().querySelector('[role=status]')?.textContent).toContain('List loaded on');

    refresh()?.click();
    refresh()?.click();
    await vi.waitFor(() => expect(page().textContent).toContain('Loading the open cases'));
    // The old list stays readable until the new one is there.
    expect(page().querySelector('tbody tr')).not.toBeNull();
    await answer([]);
    expect(page().querySelector('tbody tr')).toBeNull();
  });

  it('says what is wrong and tries again', async () => {
    server.expectOne(LIST).error(new ProgressEvent('error'));
    await harness.fixture.whenStable();
    expect(page().querySelector('[role=alert]')?.textContent).toContain('No connection');
    expect(refresh()?.textContent?.trim()).toBe('Try again');

    refresh()?.click();
    await vi.waitFor(() => expect(page().textContent).toContain('Loading the open cases'));
    await answer([row('a')]);
    expect(page().querySelector('[role=alert]')).toBeNull();
    expect(page().querySelectorAll('tbody tr')).toHaveLength(1);
  });
});
