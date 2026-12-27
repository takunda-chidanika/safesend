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
  readonly refresh = output();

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
