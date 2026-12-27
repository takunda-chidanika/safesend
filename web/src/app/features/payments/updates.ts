import { DestroyRef, DOCUMENT, inject, Service, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { fromEvent } from 'rxjs';
import { Overview, Wallet } from './wallet';

const WHILE_PENDING = 2_000;
const WHILE_IN_REVIEW = 10_000;
const SLOWEST = 60_000;

/**
 * Keeps accounts and payments up to date while a payment is open and the tab is visible. Otherwise it asks
 * nothing, because every call keeps the login alive. The page provides it, so it ends with the page.
 */
@Service({ autoProvided: false })
export class Updates {
  private readonly wallet = inject(Wallet);
  private readonly document = inject(DOCUMENT);
  private readonly destroyRef = inject(DestroyRef);

  private readonly latest = signal<Overview | undefined>(undefined);
  private readonly failure = signal<unknown>(undefined);

  private timer?: ReturnType<typeof setTimeout>;
  private running = false;
  /** Someone asked during a call. Its answer may be too old for them. */
  private again = false;
  /** A payment may have been made that no answer has shown yet. */
  private expecting = false;
  private failures = 0;

  /** The last good answer. It stays when an update fails. */
  readonly data = this.latest.asReadonly();
  /** Why the last update failed, or empty if it worked. */
  readonly problem = this.failure.asReadonly();

  constructor() {
    fromEvent(this.document, 'visibilitychange')
      .pipe(takeUntilDestroyed())
      .subscribe(() => this.update());
    this.destroyRef.onDestroy(() => clearTimeout(this.timer));
    this.update();
  }

  /** After sending a payment, whatever came back. Goes on until one update has worked. */
  expectChange(): void {
    this.expecting = true;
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
    // With nothing to show yet, the page goes back to "loading".
    if (!this.latest()) this.failure.set(undefined);

    this.wallet
      .overview()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (overview) => {
          this.latest.set(overview);
          this.failure.set(undefined);
          this.failures = 0;
          if (!this.again) this.expecting = false;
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
    if (delay && !this.document.hidden) this.timer = setTimeout(() => this.update(), delay);
  }

  private delay(): number | undefined {
    const open = (status: string) => this.latest()?.transfers.some((item) => item.status === status);
    const normal =
      this.expecting || open('PENDING')
        ? WHILE_PENDING
        : open('IN_REVIEW')
          ? WHILE_IN_REVIEW
          : undefined;
    return normal && Math.min(normal * 2 ** this.failures, SLOWEST);
  }
}
