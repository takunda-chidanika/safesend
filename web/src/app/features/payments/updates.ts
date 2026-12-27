import { DestroyRef, DOCUMENT, inject, Service, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { fromEvent, merge } from 'rxjs';
import { Overview, Wallet } from './wallet';

const OFTEN = 2_000;
const SELDOM = 10_000;
const SLOWEST = 60_000;
/** After opening the page and after every send: often at first, then every 10 seconds, for 3 minutes. */
const OFTEN_FOR = 30_000;
/** The wallet can still accept a payment about a minute after the browser gave up. */
const WATCH_FOR = 180_000;
/** Without input for this long nobody is there, and the login must be able to end. */
const IDLE_AFTER = 600_000;
// Not "scroll": the browser also fires it when only the layout moved the page.
const INPUT = ['pointerdown', 'pointermove', 'keydown', 'touchstart', 'wheel'];

/**
 * Keeps accounts and payments up to date for 3 minutes after opening and after every send, and longer while a
 * payment is open. Never in a hidden tab or without a person, because every call keeps the login alive. The page
 * provides it, so it ends with the page.
 */
@Service({ autoProvided: false })
export class Updates {
  private readonly wallet = inject(Wallet);
  private readonly document = inject(DOCUMENT);
  private readonly destroyRef = inject(DestroyRef);

  private readonly latest = signal<Overview | undefined>(undefined);
  private readonly loaded = signal<Date | undefined>(undefined);
  private readonly ended = signal(false);
  private readonly failure = signal<unknown>(undefined);

  private timer?: ReturnType<typeof setTimeout>;
  private running = false;
  /** Someone asked during a call. Its answer may be too old for them. */
  private again = false;
  private watchedFrom = Date.now();
  private lastInput = Date.now();
  /** Updates would go on, but nobody is there. */
  private idle = false;
  private failures = 0;

  /** The last good answer. It stays when an update fails. */
  readonly data = this.latest.asReadonly();
  /** No further update comes by itself. */
  readonly stopped = this.ended.asReadonly();
  readonly loadedAt = this.loaded.asReadonly();
  /** Why the last update failed, or empty if it worked. */
  readonly problem = this.failure.asReadonly();

  constructor() {
    fromEvent(this.document, 'visibilitychange')
      .pipe(takeUntilDestroyed())
      .subscribe(() => {
        this.lastInput = Date.now();
        this.update();
      });
    // Seen here first, so nothing on the page can hide them.
    merge(...INPUT.map((type) => fromEvent(this.document, type, { capture: true, passive: true })))
      .pipe(takeUntilDestroyed())
      .subscribe(() => {
        this.lastInput = Date.now();
        if (this.idle) this.update();
      });
    this.destroyRef.onDestroy(() => clearTimeout(this.timer));
    this.update();
  }

  /**
   * After every send, whatever its result. A list without the payment proves nothing yet, and someone who trusts
   * it pays twice. So no step of the form ends this.
   */
  watch(): void {
    this.watchedFrom = Date.now();
    this.update();
  }

  /** Asks now, or directly after the call that is under way. Never two at the same time. */
  update(): void {
    clearTimeout(this.timer);
    if (this.document.hidden) return;
    if (this.running) {
      this.again = true;
      return;
    }
    this.running = true;
    this.idle = false;
    // With nothing to show yet, the page goes back to "loading".
    if (!this.latest()) this.failure.set(undefined);

    this.wallet
      .overview()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (overview) => {
          this.latest.set(overview);
          this.loaded.set(new Date());
          this.failure.set(undefined);
          this.failures = 0;
          this.planNext();
        },
        error: (error: unknown) => {
          this.failure.set(error);
          this.failures++;
          this.planNext();
        },
      });
  }

  private planNext(): void {
    this.running = false;
    if (this.again) {
      this.again = false;
      this.update();
      return;
    }
    const delay = this.delay();
    this.idle = delay !== undefined && Date.now() + delay - this.lastInput > IDLE_AFTER;
    this.ended.set(!delay || this.idle);
    if (delay && !this.idle && !this.document.hidden) this.timer = setTimeout(() => this.update(), delay);
  }

  /** Empty if there is nothing to wait for. */
  private delay(): number | undefined {
    const open = (status: string) => this.latest()?.transfers.some((item) => item.status === status);
    const watched = Date.now() - this.watchedFrom;
    const normal =
      open('PENDING') || watched < OFTEN_FOR
        ? OFTEN
        : open('IN_REVIEW') || watched < WATCH_FOR
          ? SELDOM
          : undefined;
    return normal && Math.min(normal * 2 ** this.failures, SLOWEST);
  }
}
