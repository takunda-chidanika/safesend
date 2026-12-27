import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Updates } from './updates';
import { TIME_LIMIT, TransferStatus } from './wallet';

describe('Updates', () => {
  let server: HttpTestingController;
  let updates: Updates;
  let hidden: boolean;

  const lists = () => server.match('/api/transfers');
  const answer = (...statuses: TransferStatus[]) => {
    const transfers = statuses.map((status, index) => ({ id: `${index}`, status }));
    server.expectOne('/api/transfers').flush({ transfers, hasMore: false });
    server.expectOne('/api/accounts').flush({ accounts: [] });
  };
  const fail = () => server.expectOne('/api/transfers').error(new ProgressEvent('error'));
  const show = (visible: boolean) => {
    hidden = !visible;
    document.dispatchEvent(new Event('visibilitychange'));
  };
  /** No call up to one moment before, and one call then. */
  const expectNextAfter = (time: number) => {
    vi.advanceTimersByTime(time - 1);
    server.expectNone('/api/transfers');
    vi.advanceTimersByTime(1);
  };
  const expectNoMore = () => {
    vi.advanceTimersByTime(3_600_000);
    server.verify();
  };

  beforeEach(() => {
    vi.useFakeTimers();
    hidden = false;
    vi.spyOn(document, 'hidden', 'get').mockImplementation(() => hidden);
    TestBed.configureTestingModule({ providers: [Updates, provideHttpClientTesting()] });
    server = TestBed.inject(HttpTestingController);
    updates = TestBed.inject(Updates);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('asks every 2 seconds while a payment is being processed', () => {
    answer('IN_REVIEW', 'PENDING');
    expectNextAfter(2_000);
    answer('PENDING');
    expectNextAfter(2_000);
    answer('COMPLETED');
    expectNoMore();
  });

  it('asks every 10 seconds while a person is checking one', () => {
    answer('COMPLETED', 'IN_REVIEW');
    expectNextAfter(10_000);
    answer('REJECTED');
    expectNoMore();
  });

  it.each([[[]], [['COMPLETED', 'REJECTED']]] as TransferStatus[][][])(
    'asks once if nothing is open: %s',
    (statuses) => {
      answer(...statuses);
      expectNoMore();
    },
  );

  it('reads the balance after the list, so that it is never older', () => {
    const [list] = lists();
    server.expectNone('/api/accounts');
    list.flush({ transfers: [], hasMore: true });
    expect(updates.data()).toBeUndefined();
    server.expectOne('/api/accounts').flush({ accounts: [] });
    expect(updates.data()).toEqual({ accounts: [], transfers: [], hasMore: true });
  });

  it('asks nothing while the tab is hidden, and at once when it is visible again', () => {
    answer('PENDING');
    show(false);
    expectNoMore();
    show(true);
    answer('PENDING');
    expectNextAfter(2_000);
    answer('COMPLETED');
  });

  it('plans nothing if the tab was hidden during a call', () => {
    show(false);
    answer('PENDING');
    expectNoMore();
  });

  it('never has two calls at the same time, and asks again after a call that began too early', () => {
    const [early] = lists();
    updates.expectChange();
    show(true);
    expect(lists()).toHaveLength(0);

    // This answer was read before the payment, so nothing looks open.
    early.flush({ transfers: [], hasMore: false });
    expect(lists()).toHaveLength(0);
    server.expectOne('/api/accounts').flush({ accounts: [] });
    answer('PENDING');
    expectNextAfter(2_000);
    answer('COMPLETED');
    expectNoMore();
  });

  it('gets slower after errors, keeps the old data, and recovers', () => {
    answer('PENDING');
    const old = updates.data();
    vi.advanceTimersByTime(2_000);
    for (const wait of [4_000, 8_000, 16_000, 32_000, 60_000, 60_000]) {
      fail();
      expect(updates.data()).toBe(old);
      expect(updates.problem()).toBeDefined();
      expectNextAfter(wait);
    }
    answer('PENDING');
    expect(updates.problem()).toBeUndefined();
    expectNextAfter(2_000);
    answer('COMPLETED');
  });

  it('keeps asking after a clear answer until one update worked', () => {
    answer();
    updates.expectChange();
    fail();
    expectNextAfter(4_000);
    answer('COMPLETED');
    expectNoMore();
  });

  describe('while it is unclear if a payment arrived', () => {
    /** Answers every call for this long, and says when each one came, in seconds. */
    const callsFor = (seconds: number, reply: () => void) => {
      const calls: number[] = [];
      for (let second = 0; second < seconds; second++) {
        try {
          reply();
          calls.push(second);
        } catch {
          // No call in this second.
        }
        vi.advanceTimersByTime(1_000);
      }
      return calls;
    };

    it('goes on although the list does not show it yet, then slower, and ends', () => {
      answer('COMPLETED');
      updates.watch(true);
      const calls = callsFor(3_600, () => answer('COMPLETED'));
      expect(calls.slice(0, 4)).toEqual([0, 2, 4, 6]);
      const last = calls.at(-1)!;
      expect(last - calls.at(-2)!).toBe(10);
      // The wallet can still accept the payment about a minute later.
      expect(last).toBeGreaterThan(120);
      expect(last).toBeLessThanOrEqual(180);
      expectNoMore();
    });

    it('ends also if every update fails', () => {
      answer();
      updates.expectChange();
      updates.watch(true);
      const calls = callsFor(3_600, fail);
      expect(calls.length).toBeGreaterThan(3);
      expect(calls.at(-1)).toBeLessThanOrEqual(240);
      expectNoMore();
    });

    it('stops when it is clear, and while the tab is hidden', () => {
      answer();
      updates.watch(true);
      answer();
      show(false);
      expectNoMore();
      updates.watch(true);
      expectNoMore();
      show(true);
      answer();
      updates.watch(false);
      vi.advanceTimersByTime(2_000);
      server.match('/api/transfers').forEach((call) => call.flush({ transfers: [] }));
      server.match('/api/accounts').forEach((call) => call.flush({ accounts: [] }));
      expectNoMore();
    });
  });

  it('knows when the list was loaded, not when an update failed', () => {
    answer('PENDING');
    const loaded = updates.loadedAt();
    expect(loaded).toEqual(new Date());
    vi.advanceTimersByTime(2_000);
    fail();
    expect(updates.loadedAt()).toBe(loaded);
  });

  it('does not try again by itself if nothing is open', () => {
    fail();
    expect(updates.problem()).toBeDefined();
    expectNoMore();

    updates.update();
    expect(updates.problem()).toBeUndefined();
    answer();
  });

  it('gives up on a call without an answer', () => {
    answer('PENDING');
    vi.advanceTimersByTime(2_000);
    const [stuck] = lists();
    vi.advanceTimersByTime(TIME_LIMIT);
    expect(stuck.cancelled).toBe(true);
    expect(updates.problem()).toBeDefined();
  });

  it('ends with the page', () => {
    answer('PENDING');
    vi.advanceTimersByTime(2_000);
    const [open] = lists();
    TestBed.resetTestingModule();
    expect(open.cancelled).toBe(true);
    document.dispatchEvent(new Event('visibilitychange'));
    vi.advanceTimersByTime(3_600_000);
    expect(vi.getTimerCount()).toBe(0);
  });
});
