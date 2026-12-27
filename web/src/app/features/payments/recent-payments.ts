import { DatePipe } from '@angular/common';
import { Component, effect, input, output, signal } from '@angular/core';
import { MatButton } from '@angular/material/button';
import { AmountPipe } from '../../shared/amount-pipe';
import { STATUS_WORDS } from './status-words';
import { Transfer, TransferStatus } from './wallet';

@Component({
  imports: [AmountPipe, DatePipe, MatButton],
  selector: 'app-recent-payments',
  styleUrl: './recent-payments.scss',
  templateUrl: './recent-payments.html',
})
export class RecentPayments {
  readonly transfers = input.required<readonly Transfer[]>();
  readonly hasMore = input.required<boolean>();
  readonly loadedAt = input.required<Date | undefined>();
  /** No further update comes by itself. */
  readonly stopped = input.required<boolean>();
  /** The form is waiting for an answer, and announces the payment itself if it is a clear one. */
  readonly sending = input.required<boolean>();
  readonly announced = input.required<readonly unknown[]>();
  readonly refresh = output();

  /** What screen readers hear: only what changed in the last update that changed something. */
  protected readonly news = signal<readonly Transfer[]>([]);
  protected readonly words = STATUS_WORDS;

  private known?: Map<string, TransferStatus>;

  constructor() {
    effect(() => {
      const transfers = this.transfers();
      const announced = this.announced();
      // News waits for the answer. Otherwise the list and the form could both announce the same payment.
      if (this.sending()) return;
      const known = this.known;
      this.known = new Map(transfers.map((transfer) => [keyOf(transfer), transfer.status]));
      // The first list is no news.
      const news = transfers.filter((transfer) => {
        const before = known?.get(keyOf(transfer));
        return known && before !== transfer.status && !(transfer.status === 'PENDING' && announced.includes(transfer.id));
      });
      if (news.length) this.news.set(news);
    });
  }

  protected readonly keyOf = keyOf;
}

/** A payment between two own accounts is in the list twice, once in each direction. */
function keyOf(transfer: Transfer): string {
  return transfer.direction + transfer.id;
}
