import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from '../../app.routes';
import { KEYCLOAK } from '../../core/keycloak';
import { Session } from '../../core/session';
import { FakeKeycloak } from '../../../testing/fake-keycloak';
import { ComparisonResult, Disagreement } from './comparison-api';

const ADDRESS = '/api/fraud/comparison';
const row = (more: Partial<Disagreement> = {}): Disagreement => ({
  decidedAt: '2026-12-27T18:30:00.123456Z',
  amount: '3500.00',
  currency: 'USD',
  mode: 'SHADOW',
  oldDecision: 'APPROVE',
  newDecision: 'REVIEW',
  newScore: 45,
  newReasons: ['NEW_RECIPIENT', 'SHARED_DEVICE'],
  finalDecision: 'APPROVE',
  ...more,
});
/** The six counts of the pairs, from which the other numbers follow, as in the service. */
const result = (counts: number[], more: Partial<ComparisonResult> = {}): ComparisonResult => {
  const compared = counts.reduce((sum, count) => sum + count, 0);
  const notCompared = more.notCompared ?? { onlyOldRule: 0, newRulesFailed: 0 };
  return {
    mode: 'SHADOW',
    total: compared + notCompared.onlyOldRule + notCompared.newRulesFailed,
    compared,
    agreed: counts[0] + counts[4],
    notCompared,
    pairs: ['APPROVE', 'REVIEW'].flatMap((oldDecision, side) =>
      ['APPROVE', 'REVIEW', 'BLOCK'].map((newDecision, index) => ({
        oldDecision,
        newDecision,
        count: counts[side * 3 + index],
      })),
    ),
    disagreements: [],
    hasMore: false,
    ...more,
  };
};
const NONE = [0, 0, 0, 0, 0, 0];

describe('Comparison', () => {
  let server: HttpTestingController;
  let harness: RouterTestingHarness;
  const page = () => harness.routeNativeElement as HTMLElement;
  /** What is on the page, with single spaces. */
  const text = (selector?: string) =>
    (selector ? page().querySelector(selector) : page())?.textContent?.replace(/\s+/g, ' ').trim();
  const refresh = () => page().querySelector('button');
  const loading = () =>
    vi.waitFor(() => expect(page().textContent).toContain('Loading the comparison'));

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
    await harness.navigateByUrl('/comparison');
    await loading();
  });

  afterEach(() => server.verify());

  const answer = async (body: ComparisonResult) => {
    server.expectOne(ADDRESS).flush(body);
    await harness.fixture.whenStable();
  };

  it('shows the numbers, the mode and what could not be compared', async () => {
    await answer(
      result([7, 3, 1, 1, 1, 0], { notCompared: { onlyOldRule: 80, newRulesFailed: 2 } }),
    );
    expect(text('.numbers')).toBe('Payments compared13Both agree8They differ5');
    expect(text('.mode')).toBe(
      'Mode now: SHADOW. The old rule decides. The new rules only watch, so they stop no payment.',
    );
    expect(text()).toContain('82 payments could not be compared.');
    expect(text()).not.toContain('FRAUD_MODE');
  });

  it('has a number and a word for each bar, and hides the bars from screen readers', async () => {
    await answer(result([7, 3, 1, 1, 1, 0]));
    const [decided, pairs] = page().querySelectorAll('.chart');

    expect([...decided.children].map((item) => item.textContent?.replace(/\s+/g, ' ').trim())).toEqual([
      'ApproveOld rule11New rules8',
      'ReviewOld rule2New rules4',
      'BlockOld rule0New rules1',
    ]);
    expect(pairs.children).toHaveLength(6);
    expect(pairs.children[1].textContent).toMatch(/Old rule: Approve\. New rules: Review\s*3/);
    // The colours of old and new belong only to what is old or new.
    expect(decided.querySelectorAll('rect.old, rect.new')).toHaveLength(6);
    expect(pairs.querySelector('.old, .new')).toBeNull();
    const pictures = [...page().querySelectorAll('svg')];
    expect(pictures.every((item) => item.getAttribute('aria-hidden') === 'true')).toBe(true);
    // NGINX forbids these.
    expect(page().querySelector('.charts [style]')).toBeNull();
  });

  it('lists the differences in the order of the service', async () => {
    await answer(
      result([0, 1, 0, 1, 0, 0], {
        disagreements: [
          row({ amount: '9999999999999999.99', newDecision: 'BLOCK', newScore: 90 }),
          row({
            mode: 'LIVE',
            oldDecision: 'REVIEW',
            newDecision: 'APPROVE',
            newScore: 0,
            newReasons: [],
            finalDecision: 'REVIEW',
          }),
        ],
      }),
    );
    const [first, second] = [...page().querySelectorAll('tbody tr')];
    for (const part of [
      '2026',
      '9,999,999,999,999,999.99 USD',
      'Block, score 90',
      'The sender has never paid this account before',
      'Shared device (SHARED_DEVICE)',
      'Not stopped',
      'The new rules only watched',
    ]) {
      expect(first.textContent).toContain(part);
    }
    expect(second.textContent).toContain('Approve, score 0');
    expect(second.textContent).toContain('Held for a person');
    expect(second.textContent).toContain('safeguard');
    expect(second.querySelector('ul')).toBeNull();
    expect(text()).toContain('It is not how the payment ended');
    expect(page().querySelector('.more')).toBeNull();
  });

  it('says that there are more differences', async () => {
    await answer(result([0, 1500, 0, 0, 0, 0], { disagreements: [row(), row()], hasMore: true }));
    expect(text('.more')).toContain('These are the newest 2 of 1,500.');
  });

  it('says that both agreed about everything', async () => {
    await answer(result([4, 0, 0, 0, 1, 0]));
    expect(text('.empty')).toBe('The old rule and the new rules agreed about all 5 payments.');
    expect(page().querySelector('table')).toBeNull();
  });

  it('says that there are no payments at all', async () => {
    await answer(result(NONE));
    expect(text('.empty')).toContain('not decided about any payment yet');
    expect(page().querySelector('.chart, .numbers, table')).toBeNull();
  });

  it('explains how to compare when only the old rule ran', async () => {
    await answer(
      result(NONE, { mode: 'LEGACY', notCompared: { onlyOldRule: 9, newRulesFailed: 0 } }),
    );
    expect(text('.switch')).toContain('sets FRAUD_MODE to SHADOW and restarts it');
    expect(text()).toContain('9 payments could not be compared, because only the old rule');
    expect(text('.empty')).toContain('No payment has been compared yet');
    expect(page().querySelector('.chart, .numbers, table')).toBeNull();
  });

  it('keeps showing older differences in LEGACY', async () => {
    await answer(result([0, 1, 0, 0, 0, 0], { mode: 'LEGACY', disagreements: [row()] }));
    expect(page().querySelector('.switch')).not.toBeNull();
    expect(page().querySelectorAll('tbody tr')).toHaveLength(1);
  });

  it('loads again only with the button, once for a double click', async () => {
    await answer(result([0, 1, 0, 0, 0, 0], { disagreements: [row()] }));
    expect(text('[role=status]')).toContain('Comparison loaded on');

    refresh()?.click();
    refresh()?.click();
    await loading();
    // The old numbers stay readable until the new ones are there.
    expect(page().querySelector('tbody tr')).not.toBeNull();
    await answer(result([1, 0, 0, 0, 0, 0]));
    expect(page().querySelector('tbody tr')).toBeNull();
    expect(text('.empty')).toContain('agreed about the 1 payment.');
  });

  it('says what is wrong and tries again', async () => {
    server.expectOne(ADDRESS).flush({}, { status: 503, statusText: 'Service Unavailable' });
    await harness.fixture.whenStable();
    expect(text('[role=alert]')).toContain('not ready right now');
    expect(refresh()?.textContent?.trim()).toBe('Try again');

    refresh()?.click();
    await loading();
    await answer(result(NONE));
    expect(page().querySelector('[role=alert]')).toBeNull();
  });

  it('keeps nothing when the page is left', async () => {
    await answer(result([0, 1, 0, 0, 0, 0], { disagreements: [row()] }));
    refresh()?.click();
    await loading();
    const pending = server.expectOne(ADDRESS);
    await harness.navigateByUrl('/cases');
    expect(pending.cancelled).toBe(true);
    await vi.waitFor(() => server.expectOne('/api/cases?status=OPEN'));

    await harness.navigateByUrl('/comparison');
    await loading();
    expect(page().querySelector('tbody tr, .numbers')).toBeNull();
    await answer(result(NONE));
  });
});
