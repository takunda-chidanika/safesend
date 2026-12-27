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
  /** Answers every call for this long, and says when each one came, in seconds. */
  const callsFor = (seconds: number, reply: () => void) => {
    const calls: number[] = [];
    for (let second = 0; second < seconds; second++) {
      let waiting = false;
      server.match((request) => {
        waiting ||= request.url === '/api/transfers';
        return false;
      });
      if (waiting) {
        reply();
        calls.push(second);
      }
      vi.advanceTimersByTime(1_000);
    }
    return calls;
  };
  /** The first 3 minutes, in which the page updates even if nothing is open. */
  const passOpening = (...statuses: TransferStatus[]) =>
    callsFor(190, () => answer(...statuses));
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
    passOpening('PENDING', 'IN_REVIEW');
    expect(callsFor(10, () => answer('PENDING'))).toEqual([0, 2, 4, 6, 8]);
    answer('COMPLETED');
    expectNoMore();
  });

  it('asks every 10 seconds while a person is checking one', () => {
    passOpening('IN_REVIEW');
    const calls = callsFor(60, () => answer('COMPLETED', 'IN_REVIEW'));
    expect(calls).toHaveLength(6);
    expect(calls[1] - calls[0]).toBe(10);
    vi.advanceTimersByTime(10_000);
    answer('REJECTED');
    expectNoMore();
  });

  /** Often for 30 seconds, then every 10, and no more after 3 minutes. */
  const expectThreeMinutes = (calls: number[]) => {
    expect(calls.slice(0, 17)).toEqual([
      0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30, 40,
    ]);
    expect(calls.at(-1)).toBe(180);
    expectNoMore();
  };

  it.each([[[]], [['COMPLETED', 'REJECTED']]] as TransferStatus[][][])(
    'asks for 3 minutes after the page opened, if nothing is open: %s',
    (statuses) => {
      expectThreeMinutes(callsFor(3_600, () => answer(...statuses)));
    },
  );

  it('asks for 3 minutes again after every send', () => {
    passOpening();
    updates.watch();
    expectThreeMinutes(callsFor(3_600, () => answer('COMPLETED')));
  });

  it('stops also if every update fails', () => {
    const calls = callsFor(3_600, fail);
    expect(calls.length).toBeGreaterThan(3);
    expect(calls.at(-1)).toBeLessThanOrEqual(240);
    expectNoMore();
  });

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
    // The 3 minutes went by while it was hidden.
    expectNoMore();
  });

  it('plans nothing if the tab was hidden during a call', () => {
    show(false);
    answer('PENDING');
    expectNoMore();
  });

  it('never has two calls at the same time, and asks again after a call that began too early', () => {
    const [early] = lists();
    updates.watch();
    show(true);
    expect(lists()).toHaveLength(0);

    early.flush({ transfers: [], hasMore: false });
    expect(lists()).toHaveLength(0);
    server.expectOne('/api/accounts').flush({ accounts: [] });
    answer('PENDING');
    expectNextAfter(2_000);
    answer('COMPLETED');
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

  describe('without input from the person', () => {
    const IDLE = 600;
    const inReview = () => answer('IN_REVIEW');

    it('stops after 10 minutes, although a payment is open, and says so', () => {
      expect(updates.stopped()).toBe(false);
      const calls = callsFor(IDLE - 60, inReview);
      expect(updates.stopped()).toBe(false);
      calls.push(...callsFor(3_600, inReview).map((second) => second + IDLE - 60));
      expect(calls.at(-1)).toBeGreaterThanOrEqual(IDLE - 20);
      expect(calls.at(-1)).toBeLessThanOrEqual(IDLE);
      expect(updates.stopped()).toBe(true);
      expectNoMore();
    });

    it.each(['pointerdown', 'pointermove', 'keydown', 'touchstart', 'wheel'])(
      'starts again at the next input: %s',
      (type) => {
        callsFor(3_600, inReview);
        expectNoMore();
        document.body.dispatchEvent(new Event(type, { bubbles: true }));
        answer('IN_REVIEW');
        expect(updates.stopped()).toBe(false);
        expectNextAfter(10_000);
        inReview();
      },
    );

    it('does not start again when only the layout moved the page', () => {
      callsFor(3_600, inReview);
      document.body.dispatchEvent(new Event('scroll'));
      document.dispatchEvent(new Event('scroll'));
      expectNoMore();
      expect(updates.stopped()).toBe(true);
    });

    it('starts again when the tab becomes visible', () => {
      callsFor(3_600, inReview);
      show(false);
      expectNoMore();
      show(true);
      answer('IN_REVIEW');
      expect(updates.stopped()).toBe(false);
      expectNextAfter(10_000);
      inReview();
    });

    it('goes on while the person does something, and asks nothing extra for it', () => {
      for (let i = 0; i < 6; i++) {
        callsFor(300, inReview);
        document.body.dispatchEvent(new Event('keydown', { bubbles: true }));
      }
      expect(callsFor(60, inReview).length).toBeLessThanOrEqual(6);
      expect(updates.stopped()).toBe(false);
    });

    it('does not start again if nothing is open', () => {
      callsFor(900, () => answer('COMPLETED'));
      expect(updates.stopped()).toBe(true);
      document.body.dispatchEvent(new Event('keydown', { bubbles: true }));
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

  it('goes back to loading when the person asks again after a failed start', () => {
    callsFor(3_600, fail);
    expect(updates.problem()).toBeDefined();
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

  it('leaves no listener behind', () => {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [Updates, provideHttpClientTesting()] });
    const added = vi.spyOn(document, 'addEventListener');
    const removed = vi.spyOn(document, 'removeEventListener');
    TestBed.inject(Updates);
    const listeners = added.mock.calls.map(([type, listener]) => [type, listener]);
    expect(listeners.length).toBeGreaterThan(1);
    TestBed.resetTestingModule();
    expect(removed.mock.calls.map(([type, listener]) => [type, listener])).toEqual(
      expect.arrayContaining(listeners),
    );
  });

  it('ends with the page', () => {
    answer('PENDING');
    vi.advanceTimersByTime(2_000);
    const [open] = lists();
    TestBed.resetTestingModule();
    expect(open.cancelled).toBe(true);
    document.dispatchEvent(new Event('visibilitychange'));
    document.dispatchEvent(new Event('keydown'));
    vi.advanceTimersByTime(3_600_000);
    expect(vi.getTimerCount()).toBe(0);
  });
});
