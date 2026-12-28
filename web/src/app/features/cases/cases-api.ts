import { HttpClient } from '@angular/common/http';
import { inject, Service } from '@angular/core';
import { Observable } from 'rxjs';

export type Decision = 'APPROVE' | 'REJECT';

/** One line of the list. Times are UTC. */
export interface CaseSummary {
  readonly id: string;
  /** Text such as `"10000.00"`. Never make a number of it. */
  readonly amount: string;
  readonly currency: string;
  /** Null when the old rule decided, because that one has no score. */
  readonly score: number | null;
  /** Codes. New ones can appear at any time. */
  readonly reasons: readonly string[];
  readonly status: string;
  /** When fraud sent the payment to a person. */
  readonly heldSince: string;
  readonly openedAt: string;
}

export interface OpenCases {
  readonly cases: readonly CaseSummary[];
  /** There are cases that the list does not show. */
  readonly hasMore: boolean;
}

/** What the fraud service says about a held payment. All of it is plain text. */
export interface PaymentSummary {
  /** `RULES` or `AI`. Anything else is shown as AI, the more careful of the two. */
  readonly writtenBy: string;
  readonly whatHappened: string;
  /** A list that is null or missing is an empty one. */
  readonly reasons?: readonly { readonly code: string; readonly explanation: string }[] | null;
  readonly whatToCheck?: readonly string[] | null;
  readonly createdAt: string;
}

/** `resolvedAt`, `resolvedBy` and `note` are null while the case is open. */
export interface CaseDetails extends CaseSummary {
  readonly transferId: string;
  readonly senderAccountId: string;
  readonly recipientAccountId: string;
  readonly decidedBy: string;
  readonly resolvedAt: string | null;
  readonly resolvedBy: string | null;
  readonly note: string | null;
  /** Null when there is none. An older case service does not send it at all. */
  readonly summary?: PaymentSummary | null;
}

export interface ResolveRequest {
  readonly decision: Decision;
  readonly note: string;
}

/** The calls of the case service. It keeps nothing, because it lives longer than a login. */
@Service()
export class CasesApi {
  private readonly http = inject(HttpClient);

  open(): Observable<OpenCases> {
    return this.http.get<OpenCases>('/api/cases', { params: { status: 'OPEN' } });
  }

  /** The service writes each of these calls to the audit log, so never call it without a reason. */
  read(id: string): Observable<CaseDetails> {
    return this.http.get<CaseDetails>(`/api/cases/${encodeURIComponent(id)}`);
  }

  /** The same person can send the same decision and note again: the service saves them only once. */
  resolve(id: string, request: ResolveRequest): Observable<CaseDetails> {
    return this.http.post<CaseDetails>(`/api/cases/${encodeURIComponent(id)}/resolve`, request);
  }
}
