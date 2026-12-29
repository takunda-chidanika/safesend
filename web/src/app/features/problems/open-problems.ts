import {
  computed,
  DOCUMENT,
  effect,
  inject,
  Injector,
  Service,
  signal,
  untracked,
} from '@angular/core';
import { Subscription } from 'rxjs';
import { Session } from '../../core/session';
import { ProblemsApi } from './problems-api';

const EVERY = 60_000;

/**
 * How many set-aside events are open, for the menu. Only an analyst ever asks for it, and always in the
 * background: it neither extends the login nor ends it.
 */
@Service()
export class OpenProblems {
  private readonly api = inject(ProblemsApi);
  private readonly session = inject(Session);
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);

  private readonly latest = signal(0);
  private readonly analyst = computed(() => this.session.role() === 'analyst');
  private call?: Subscription;

  readonly count = this.latest.asReadonly();
  /**
   * How many results of sending have arrived. Kept here, because a result can arrive after its page was left.
   * A list that was asked for before the last one is old.
   */
  results = 0;

  /** From now on: asks at once and then once a minute, for as long as an analyst is logged in. */
  watch(): void {
    effect(
      (onCleanup) => {
        if (!this.analyst()) return;
        // Untracked, or every refresh of the token would start all of this again.
        untracked(() => this.refresh());
        const timer = setInterval(() => {
          if (!this.document.hidden) this.refresh();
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
    this.call = this.api.list(true).subscribe({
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
