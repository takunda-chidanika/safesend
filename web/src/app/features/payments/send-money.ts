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
  output,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { form, FormField, validate } from '@angular/forms/signals';
import { MatButton } from '@angular/material/button';
import { MatError, MatFormField, MatHint, MatLabel } from '@angular/material/form-field';
import { MatInput } from '@angular/material/input';
import { readableProblem } from '../../core/problem';
import { AmountPipe } from '../../shared/amount-pipe';
import { Loading } from '../../shared/loading';
import { ProblemBox } from '../../shared/problem-box';
import { amountMistake, recipientMistake, toAmount } from './payment-rules';
import { isStatus } from './status-words';
import { Account, TransferRequest, Wallet } from './wallet';

/** One payment, from the confirmation until a clear answer. The key and the request never change. */
interface Attempt {
  readonly key: string;
  readonly request: TransferRequest;
  readonly sender: Account;
}

const HEADINGS = {
  form: 'Send money',
  confirm: 'Check your payment',
  sending: 'Sending your payment',
  unclear: 'We do not know if your payment went through',
  startOver: 'Start a new payment?',
};
type Step = keyof typeof HEADINGS;

const EMPTY = { sender: '', recipient: '', amount: '' };
/** The wallet's own refusals. This try moved no money, but an earlier one with the same key still can. */
const REFUSALS = [400, 404, 409, 422];

/** The form, the confirmation and the sending. Whatever is unclear is never sent with a new key by accident. */
@Component({
  imports: [
    AmountPipe,
    FormField,
    Loading,
    MatButton,
    MatError,
    MatFormField,
    MatHint,
    MatInput,
    MatLabel,
    ProblemBox,
  ],
  selector: 'app-send-money',
  styleUrl: './send-money.scss',
  templateUrl: './send-money.html',
})
export class SendMoney {
  private readonly wallet = inject(Wallet);
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly heading = viewChild.required<ElementRef<HTMLElement>>('heading');

  readonly accounts = input.required<readonly Account[]>();
  /** A payment was sent, whatever its result. */
  readonly sent = output();
  /** The person is about to decide by the list. */
  readonly needsList = output();

  protected readonly step = signal<Step>('form');
  protected readonly title = computed(() => HEADINGS[this.step()]);
  protected readonly attempt = signal<Attempt | undefined>(undefined);
  /** The last payment with a clear answer. A repeated one was already there, and may be finished by now. */
  protected readonly arrived = signal<(Attempt & { repeated: boolean }) | undefined>(undefined);
  protected readonly problem = signal('');

  readonly sending = computed(() => this.step() === 'sending');
  private readonly acceptedIds = signal<readonly unknown[]>([]);
  /** The payments that this form has already announced to screen readers. */
  readonly announced = this.acceptedIds.asReadonly();

  /** An earlier try of this payment may still be waiting in the wallet. */
  private triedUnclear = false;

  private readonly typed = signal(EMPTY);
  protected readonly sender = computed(() => {
    const accounts = this.accounts();
    return accounts.length === 1
      ? accounts[0]
      : accounts.find((account) => account.id === this.typed().sender);
  });
  protected readonly amount = computed(() => toAmount(this.typed().amount));
  protected readonly fields = form(this.typed, (path) => {
    validate(path.sender, () => mistake(this.sender() ? undefined : 'Choose an account.'));
    validate(path.recipient, ({ value }) => mistake(recipientMistake(value())));
    validate(path.amount, ({ value }) => mistake(amountMistake(value())));
  });

  protected check(event: Event): void {
    event.preventDefault();
    this.fields().markAsTouched();
    const sender = this.sender();
    const amount = this.amount();
    if (this.fields().invalid() || !sender || !amount) {
      this.fields().errorSummary()[0]?.fieldTree().focusBoundControl();
      return;
    }
    this.problem.set('');
    this.arrived.set(undefined);
    this.triedUnclear = false;
    this.attempt.set({
      key: crypto.randomUUID(),
      request: {
        senderAccountId: sender.id,
        recipientAccountNumber: this.typed().recipient.trim(),
        amount,
        currency: sender.currency,
      },
      sender,
    });
    this.go('confirm');
  }

  /** The first try and every other one. The step changes at once, so a second click finds nothing to send. */
  protected send(): void {
    const attempt = this.attempt();
    if (!attempt || (this.step() !== 'confirm' && this.step() !== 'unclear')) return;
    this.go('sending');
    this.wallet
      .send(attempt.request, attempt.key)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (answer) => {
          if (isStatus(answer?.status)) {
            const repeated = answer.status !== 'PENDING';
            if (!repeated) this.acceptedIds.update((ids) => [...ids, answer.id]);
            this.arrived.set({ ...attempt, repeated });
            this.newPayment();
          } else {
            this.lock(readableProblem(undefined));
          }
          this.sent.emit();
        },
        error: (error: unknown) => {
          if (!(error instanceof HttpErrorResponse && REFUSALS.includes(error.status))) {
            this.lock(reason(error));
          } else if (this.triedUnclear) {
            this.lock(
              `This try was refused. ${readableProblem(error)} An earlier try may still go through. ` +
                'Look at "Recent payments" before you start a new payment.',
            );
          } else {
            this.problem.set(`This payment was not made. ${readableProblem(error)}`);
            this.go('form');
          }
          this.sent.emit();
        },
      });
  }

  private lock(problem: string): void {
    this.triedUnclear = true;
    this.problem.set(problem);
    this.go('unclear');
  }

  /** An empty form, so that the old payment is not sent again with two clicks. */
  protected newPayment(): void {
    this.attempt.set(undefined);
    this.problem.set('');
    this.fields().reset({ ...EMPTY, sender: this.typed().sender });
    this.go('form');
  }

  /** The button that had the focus is gone, so the focus moves to the new heading. */
  protected go(step: Step): void {
    this.step.set(step);
    if (step === 'confirm' || step === 'startOver') this.needsList.emit();
    afterNextRender(() => this.heading().nativeElement.focus(), { injector: this.injector });
  }
}

function mistake(message: string | undefined) {
  return message ? { kind: 'mistake', message } : undefined;
}

/** The page itself already says that the payment may have gone through, and what to do. */
function reason(error: unknown): string {
  const status = error instanceof HttpErrorResponse ? error.status : undefined;
  return status === 500 || status === 502 || status === 504
    ? 'SafeSend did not answer properly.'
    : readableProblem(error);
}
