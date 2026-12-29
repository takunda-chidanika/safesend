import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  afterNextRender,
  Component,
  computed,
  DestroyRef,
  ElementRef,
  inject,
  Injector,
  signal,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButton } from '@angular/material/button';
import { map } from 'rxjs';
import { readableProblem } from '../../core/problem';
import { LoginEnded, LoginNotRenewed } from '../../core/session';
import { Loading } from '../../shared/loading';
import { ProblemBox } from '../../shared/problem-box';
import { TIME } from '../../shared/words';
import { OpenProblems } from './open-problems';
import { ProblemsApi } from './problems-api';
import { eventText, statusText } from './words';

/** What the analyst does or did with one line. */
type Line =
  | { readonly step: 'asking' | 'sending' }
  | { readonly step: 'sent'; readonly status: string }
  | { readonly step: 'failed'; readonly message: string };

/** The events that services set aside, and sending them again. Only the button loads the list again. */
@Component({
  imports: [DatePipe, Loading, MatButton, ProblemBox],
  selector: 'app-problems',
  styleUrls: ['../../shared/list.scss', './problems.scss'],
  templateUrl: './problems.html',
})
export class Problems {
  private readonly api = inject(ProblemsApi);
  private readonly openProblems = inject(OpenProblems);
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly page = inject<ElementRef<HTMLElement>>(ElementRef);

  private readonly lines = signal<ReadonlyMap<string, Line>>(new Map());

  protected readonly time = TIME;
  protected readonly list = rxResource({
    stream: () =>
      this.api.list().pipe(
        map(({ events, openCount, hasMore }) => {
          this.openProblems.set(openCount);
          // The new list is newer than the results. Only what is still under way stays.
          this.lines.update(
            (lines) => new Map([...lines].filter(([, line]) => line.step === 'sending')),
          );
          return { events, hasMore, loadedAt: new Date() };
        }),
      ),
  });
  protected readonly problem = computed(() => {
    const error = this.list.error();
    // Angular wraps what is not an Error itself, and an answer with a status is one of those.
    return error && readableProblem(error.cause ?? error);
  });
  protected readonly rows = computed(() => {
    if (!this.list.hasValue()) return [];
    const lines = this.lines();
    return this.list.value().events.map((event) => {
      const line = lines.get(event.id);
      const status = line?.step === 'sent' ? line.status : event.status;
      return {
        ...event,
        sentence: eventText(event.service, event.reason),
        state: statusText(status),
        asking: line?.step === 'asking',
        canSend: status === 'OPEN' && line?.step !== 'sending',
        failed: line?.step === 'failed',
        result: resultText(line),
      };
    });
  });

  protected ask(id: string): void {
    this.put(id, { step: 'asking' });
    this.focus(id, '.cancel');
  }

  protected cancel(id: string): void {
    this.put(id, undefined);
    this.focus(id, '.again');
  }

  protected send(id: string): void {
    // A second click arrives before the button is gone.
    if (this.lines().get(id)?.step !== 'asking') return;
    this.put(id, { step: 'sending' });
    this.focus(id, '.result');
    this.api
      .replay(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ({ status }) => this.finish(id, { step: 'sent', status }),
        error: (error: unknown) => this.finish(id, { step: 'failed', message: failure(error) }),
      });
  }

  private finish(id: string, line: Line): void {
    this.put(id, line);
    this.openProblems.refresh();
  }

  private put(id: string, line: Line | undefined): void {
    this.lines.update((lines) => {
      const next = new Map(lines);
      if (line) next.set(id, line);
      else next.delete(id);
      return next;
    });
  }

  /** What had the focus is gone, so it goes to what took its place. */
  private focus(id: string, selector: string): void {
    afterNextRender(
      () =>
        this.page.nativeElement
          .querySelector<HTMLElement>(`[data-id="${id}"] ${selector}`)
          ?.focus(),
      { injector: this.injector },
    );
  }
}

function resultText(line: Line | undefined): string {
  switch (line?.step) {
    case 'sending':
      return 'Sending...';
    case 'sent':
      if (line.status === 'SENDING') {
        return 'SafeSend is sending it now. Refresh the list to see when it has gone.';
      }
      return line.status === 'SENT'
        ? 'It was sent again.'
        : `The state is now: ${statusText(line.status)}.`;
    case 'failed':
      return line.message;
    default:
      return '';
  }
}

/** Where the outcome is open, trying again is always safe. */
function failure(error: unknown): string {
  if (error instanceof HttpErrorResponse && error.status === 404) {
    return 'SafeSend no longer knows this event. Refresh the list.';
  }
  const unclear =
    error instanceof HttpErrorResponse
      ? [0, 500, 502, 504].includes(error.status)
      : !(error instanceof LoginEnded || error instanceof LoginNotRenewed);
  return unclear
    ? 'We do not know whether it will be sent. Sending it again is safe: a second click does nothing more.'
    : readableProblem(error);
}
