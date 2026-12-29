import {
  computed,
  DestroyRef,
  DOCUMENT,
  effect,
  inject,
  Injector,
  Service,
  signal,
  untracked,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { fromEvent, merge, Subscription } from 'rxjs';
import { Session } from '../../core/session';
import { ProblemsApi } from './problems-api';

const EVERY = 60_000;
/** Every call can refresh the token. Without input for this long, the login must be able to end. */
const IDLE_AFTER = 600_000;
const INPUT = ['pointerdown', 'pointermove', 'keydown', 'touchstart', 'wheel'];

/** How many set-aside events are open, for the menu. Only an analyst ever asks for it. */
@Service()
export class OpenProblems {
  private readonly api = inject(ProblemsApi);
  private readonly session = inject(Session);
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);
  private readonly destroyRef = inject(DestroyRef);

  private readonly latest = signal(0);
  private readonly analyst = computed(() => this.session.role() === 'analyst');
  private call?: Subscription;
  private lastInput = Date.now();

  readonly count = this.latest.asReadonly();

  /** From now on: asks at once and then once a minute, for as long as an analyst is logged in. */
  watch(): void {
    merge(...INPUT.map((type) => fromEvent(this.document, type, { capture: true, passive: true })))
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => (this.lastInput = Date.now()));

    effect(
      (onCleanup) => {
        if (!this.analyst()) return;
        this.lastInput = Date.now();
        // Untracked, or every refresh of the token would start all of this again.
        untracked(() => this.refresh());
        const timer = setInterval(() => {
          const idle = Date.now() - this.lastInput > IDLE_AFTER;
          if (!idle && !this.document.hidden) this.refresh();
        }, EVERY);
        onCleanup(() => {
          clearInterval(timer);
          this.set(0);
        });
      },
      { injector: this.injector },
    );
  }

  /** A failure shows nothing and keeps the last number. */
  refresh(): void {
    if (!this.analyst()) return;
    this.call?.unsubscribe();
    this.call = this.api.list().subscribe({
      next: ({ openCount }) => this.latest.set(openCount),
      error: () => undefined,
    });
  }

  /** A newer number than any that is still on its way. */
  set(count: number): void {
    this.call?.unsubscribe();
    this.latest.set(count);
  }
}
