import { DatePipe } from '@angular/common';
import { Component, effect, input, signal } from '@angular/core';
import { AmountPipe } from '../../shared/amount-pipe';
import { Transfer, TransferStatus } from './wallet';

/** The customer never sees a score or a reason, because that would teach someone how to avoid the checks. */
const STATUS_WORDS: Record<TransferStatus, string> = {
  PENDING: 'Being processed',
  IN_REVIEW: 'Being checked by a person. The money is reserved',
  COMPLETED: 'Completed',
  REJECTED: 'Not completed. The money is available again',
};

@Component({
  imports: [AmountPipe, DatePipe],
  selector: 'app-recent-payments',
  styleUrl: './recent-payments.scss',
  templateUrl: './recent-payments.html',
})
export class RecentPayments {
  readonly transfers = input.required<readonly Transfer[]>();
  readonly hasMore = input.required<boolean>();

  /** What screen readers hear: only what changed in the last update that changed something. */
  protected readonly news = signal<readonly Transfer[]>([]);
  protected readonly words = STATUS_WORDS;

  private known?: Map<string, TransferStatus>;

  constructor() {
    effect(() => {
      const transfers = this.transfers();
      const known = this.known;
      this.known = new Map(transfers.map((transfer) => [keyOf(transfer), transfer.status]));
      // The first list is no news, and the form already announces a payment that was just accepted.
      const news = transfers.filter((transfer) => {
        const before = known?.get(keyOf(transfer));
        return known && before !== transfer.status && (before || transfer.status !== 'PENDING');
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
