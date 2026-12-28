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
  input,
  OnInit,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { form, FormField, readonly, validate } from '@angular/forms/signals';
import { MatButton } from '@angular/material/button';
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { MatError, MatFormField, MatInput, MatLabel } from '@angular/material/input';
import { ActivatedRoute, CanDeactivateFn, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { readableProblem } from '../../core/problem';
import { Session } from '../../core/session';
import { AmountPipe } from '../../shared/amount-pipe';
import { Loading } from '../../shared/loading';
import { ProblemBox } from '../../shared/problem-box';
import { reasonText, TIME } from '../../shared/words';
import { Ask, Question } from './ask';
import { CaseDetails, CasesApi, Decision, ResolveRequest } from './cases-api';
import { MAX_NOTE, noteLength, noteText, resultOf, savedAs } from './decision';
import { statusText } from './words';

const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

/**
 * One case, and the decision about it. Every load is written to the audit log, so it loads once and then only
 * after a click or a 409. Everything here ends with the page.
 */
@Component({
  imports: [
    AmountPipe,
    DatePipe,
    FormField,
    Loading,
    MatButton,
    MatError,
    MatFormField,
    MatInput,
    MatLabel,
    ProblemBox,
    RouterLink,
  ],
  selector: 'app-case-view',
  styleUrl: './case-page.scss',
  templateUrl: './case-page.html',
})
export class CaseView implements OnInit {
  private readonly api = inject(CasesApi);
  private readonly dialogs = inject(MatDialog);
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly page = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly session = inject(Session);

  /** Never changes, see {@link CasePage}. */
  readonly id = input.required<string>();
  private dialog?: MatDialogRef<Ask, boolean>;

  protected readonly time = TIME;
  protected readonly maxNote = MAX_NOTE;
  protected readonly statusText = statusText;

  protected readonly found = signal<CaseDetails | undefined>(undefined);
  protected readonly missing = signal(false);
  protected readonly busy = signal<'loading' | 'sending' | undefined>(undefined);
  protected readonly problem = signal<string | undefined>(undefined);

  /** The decision on its way, or with an unclear result. While it is set, nothing else can be sent. */
  protected readonly sent = signal<ResolveRequest | undefined>(undefined);
  /** Why the result of `sent` is unclear. */
  protected readonly unclear = signal<string | undefined>(undefined);
  /** When a new look showed that the case was still open. */
  protected readonly stillOpenAt = signal<Date | undefined>(undefined);
  /** The service said that the case already has another decision. */
  protected readonly taken = signal(false);

  private readonly refusedNote = signal<{ text: string; message: string } | undefined>(undefined);
  private readonly draft = signal({ note: '' });
  protected readonly form = form(this.draft, (path) => {
    readonly(path.note, { when: () => this.sent() !== undefined });
    // Only the length. What else a note may hold is decided by the service, and shown here after its answer.
    validate(path.note, ({ value }) => {
      const length = noteLength(value());
      const refused = this.refusedNote();
      if (length === 0) return { kind: 'empty', message: 'Write a note first.' };
      if (length > MAX_NOTE) {
        return { kind: 'long', message: `The note has more than ${MAX_NOTE} characters.` };
      }
      return refused?.text === noteText(value())
        ? { kind: 'refused', message: refused.message }
        : undefined;
    });
  });

  protected readonly length = computed(() => noteLength(this.draft().note));
  protected readonly open = computed(
    () => this.found()?.status === 'OPEN' && !this.taken() && !this.missing(),
  );
  protected readonly reasons = computed(() => this.found()?.reasons.map(reasonText) ?? []);
  protected readonly explained = computed(
    () =>
      this.found()?.summary?.reasons?.map(({ code, explanation }) => ({
        rule: reasonText(code),
        explanation,
      })) ?? [],
  );
  protected readonly byMe = computed(() => {
    const by = this.found()?.resolvedBy;
    return !!by && by === this.session.userId();
  });
  /** What became of the decision that was made on this page. */
  protected readonly outcome = computed(() => {
    const found = this.found();
    const sent = this.sent();
    if (!found || found.status === 'OPEN' || !sent) return undefined;
    if (savedAs(found, sent, this.session.userId())) {
      return sent.decision === 'APPROVE'
        ? 'Your decision is saved. The money will be sent to the recipient in a moment.'
        : 'Your decision is saved. The money will be released to the sender in a moment.';
    }
    return this.byMe()
      ? 'You had already decided this case, with another decision or note. The first one counts, and the new one was not saved.'
      : 'Someone else had already decided this case. Their decision counts, and yours was not saved.';
  });

  constructor() {
    this.destroyRef.onDestroy(() => this.dialog?.close());
  }

  ngOnInit(): void {
    if (UUID.test(this.id())) this.load();
    else this.missing.set(true);
  }

  protected load(): void {
    if (this.busy()) return;
    this.busy.set('loading');
    this.problem.set(undefined);
    this.api
      .read(this.id())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (found) => this.show(found),
        error: (error: unknown) => {
          this.answered();
          if (error instanceof HttpErrorResponse && error.status === 404) this.missing.set(true);
          else this.problem.set(readableProblem(error));
        },
      });
  }

  protected async decide(decision: Decision): Promise<void> {
    const found = this.found();
    if (!found || !this.open() || this.busy() || this.sent() || this.dialog) return;
    this.form.note().markAsTouched();
    if (this.form().invalid()) {
      this.focus('textarea');
      return;
    }
    const request = { decision, note: noteText(this.draft().note) };
    const amount = new AmountPipe().transform(found.amount, found.currency);
    const approve = decision === 'APPROVE';
    const sure = await this.ask({
      title: approve ? 'Approve this payment?' : 'Reject this payment?',
      text: [
        approve
          ? `${amount} will be sent to the recipient.`
          : `${amount} will not be sent. The money is released to the sender.`,
        'This decision is final. Nobody can change it.',
      ],
      no: 'Cancel',
      yes: approve ? 'Approve payment' : 'Reject payment',
    });
    if (sure) this.send(request);
  }

  /** Also for "Try again", with the very same request. The service then saves it only once. */
  protected send(request: ResolveRequest): void {
    if (this.busy() || this.destroyRef.destroyed) return;
    this.sent.set(request);
    this.busy.set('sending');
    this.problem.set(undefined);
    this.stillOpenAt.set(undefined);
    this.api
      .resolve(this.id(), request)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (found) => this.show(found),
        error: (error: unknown) => this.notSaved(request, error),
      });
  }

  /** Asks before a note is lost. A login that has ended never waits for an answer. */
  async mayLeave(): Promise<boolean> {
    const nothingToLose = !this.sent() && this.length() === 0;
    if (!this.session.loggedIn() || !this.open() || nothingToLose) return true;
    return this.ask({
      title: 'Leave this case?',
      text: [
        this.sent()
          ? 'We do not know yet whether your decision was saved. To find out later, open the case again.'
          : 'You have not decided yet, and your note will be lost.',
      ],
      no: 'Stay',
      yes: 'Leave',
    });
  }

  private notSaved(request: ResolveRequest, error: unknown): void {
    const result = resultOf(error, this.unclear() !== undefined);
    this.answered();
    switch (result.kind) {
      case 'taken':
        this.taken.set(true);
        this.load();
        return;
      case 'missing':
        this.missing.set(true);
        return;
      case 'unclear':
        this.unclear.set(reason(error));
        return;
      case 'bad-note':
        this.refusedNote.set({ text: request.note, message: result.message });
        this.focus('textarea');
        break;
      case 'refused':
        this.problem.set(readableProblem(error));
    }
    this.sent.set(undefined);
    this.unclear.set(undefined);
  }

  private show(found: CaseDetails): void {
    this.answered();
    this.found.set(found);
    if (found.status === 'OPEN' && this.sent()) this.stillOpenAt.set(new Date());
  }

  /** An answer can make an open question wrong, such as "Leave?" while the decision was being sent. */
  private answered(): void {
    this.busy.set(undefined);
    this.dialog?.close();
    // What had the focus may be gone. On the first load the heading keeps it.
    if (this.found()) this.focus('.state');
  }

  protected focus(selector: string): void {
    afterNextRender(
      () => this.page.nativeElement.querySelector<HTMLElement>(selector)?.focus(),
      { injector: this.injector },
    );
  }

  private async ask(question: Question): Promise<boolean> {
    this.dialog?.close();
    const dialog = this.dialogs.open<Ask, Question, boolean>(Ask, {
      data: question,
      ariaDescribedBy: 'question',
      // The first one, which is always the harmless answer.
      autoFocus: 'button',
      exitAnimationDuration: 0,
    });
    this.dialog = dialog;
    const answer = await firstValueFrom(dialog.afterClosed());
    if (this.dialog === dialog) this.dialog = undefined;
    return answer === true;
  }
}

/** The usual text for a broken answer says to check first. Here, trying again is always safe. */
function reason(error: unknown): string {
  const usual =
    !(error instanceof HttpErrorResponse) || [0, 401, 403, 429, 503].includes(error.status);
  return usual ? readableProblem(error) : 'SafeSend did not answer properly.';
}

/**
 * The Back button can lead from one case straight to another. The router then keeps the page, so the case in it is
 * replaced as a whole. Otherwise a note or a decision could end up at the wrong case.
 */
@Component({
  imports: [CaseView],
  selector: 'app-case-page',
  template: `
    @for (id of ids(); track id) {
      <app-case-view [id]="id" />
    }
  `,
})
export class CasePage {
  private readonly params = toSignal(inject(ActivatedRoute).paramMap, { requireSync: true });
  private readonly view = viewChild(CaseView);

  protected readonly ids = computed(() => [this.params().get('id') ?? '']);

  mayLeave(): boolean | Promise<boolean> {
    return this.view()?.mayLeave() ?? true;
  }
}

/** The router has no page to give when app.html has already removed it, on the way to the login page. */
export const askBeforeLeaving: CanDeactivateFn<CasePage> = (page: CasePage | null) =>
  page?.mayLeave() ?? true;
