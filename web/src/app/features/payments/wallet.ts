import { HttpClient } from '@angular/common/http';
import { inject, Service } from '@angular/core';
import { map, Observable, switchMap, timeout } from 'rxjs';

export interface Account {
  readonly id: string;
  /** Masked, such as `******0001`. */
  readonly accountNumber: string;
  readonly balance: string;
  readonly reserved: string;
  readonly available: string;
  readonly currency: string;
}

export type TransferStatus = 'PENDING' | 'IN_REVIEW' | 'COMPLETED' | 'REJECTED';

export interface Transfer {
  readonly id: string;
  readonly direction: 'SENT' | 'RECEIVED';
  readonly otherAccountNumber: string;
  readonly amount: string;
  readonly currency: string;
  readonly status: TransferStatus;
  readonly occurredAt: string;
}

export interface Overview {
  readonly accounts: readonly Account[];
  readonly transfers: readonly Transfer[];
  readonly hasMore: boolean;
}

export interface TransferRequest {
  readonly senderAccountId: string;
  readonly recipientAccountNumber: string;
  readonly amount: string;
  readonly currency: string;
}

/** Read with care, because an answer that is not the wallet's leaves the result unclear. */
export interface SendAnswer {
  readonly id?: unknown;
  readonly status?: unknown;
}

/** Longer than the load balancer waits. Without it, a dead connection would leave the page waiting for minutes. */
export const TIME_LIMIT = 40_000;

/** The calls to the wallet. It remembers nothing, because it outlives the page. */
@Service()
export class Wallet {
  private readonly http = inject(HttpClient);

  /**
   * One after the other, so that the balance is never older than the list. The other way round, a payment could
   * finish in between, and the page would stop updating with the old balance on it.
   */
  overview(): Observable<Overview> {
    return this.http.get<Omit<Overview, 'accounts'>>('/api/transfers').pipe(
      switchMap(({ transfers, hasMore }) =>
        this.http
          .get<Pick<Overview, 'accounts'>>('/api/accounts')
          .pipe(map(({ accounts }) => ({ accounts, transfers, hasMore }))),
      ),
      timeout(TIME_LIMIT),
    );
  }

  /**
   * The same key with the same request never moves the money twice. A repeated key answers with the payment as it
   * is now, so its status can be any.
   */
  send(request: TransferRequest, idempotencyKey: string): Observable<SendAnswer | null> {
    return this.http
      .post<SendAnswer | null>('/api/transfers', request, { headers: { 'Idempotency-Key': idempotencyKey } })
      .pipe(timeout(TIME_LIMIT));
  }
}
