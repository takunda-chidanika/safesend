import { HttpClient } from '@angular/common/http';
import { inject, Service } from '@angular/core';
import { Observable } from 'rxjs';

/** How often the old rule and the new rules decided this about the same payment. */
export interface Pair {
  readonly oldDecision: string;
  readonly newDecision: string;
  readonly count: number;
}

/** A payment about which the two sets of rules said something else. It has no ID, on purpose. */
export interface Disagreement {
  /** UTC. */
  readonly decidedAt: string;
  /** Text such as `"3500.00"`. Never make a number of it. */
  readonly amount: string;
  readonly currency: string;
  /** The mode that ran when this payment was decided. */
  readonly mode: string;
  readonly oldDecision: string;
  /** What the new rules said themselves, before the safeguard for large payments. */
  readonly newDecision: string;
  readonly newScore: number;
  /** Codes. New ones can appear at any time. */
  readonly newReasons: readonly string[];
  /** What the fraud check then did. An analyst may have decided about the payment afterwards. */
  readonly finalDecision: string;
}

/** Decisions and modes are text, because new ones must stay readable. */
export interface ComparisonResult {
  /** The mode that runs now. */
  readonly mode: string;
  /** `compared`, `onlyOldRule` and `newRulesFailed` together. */
  readonly total: number;
  readonly compared: number;
  readonly agreed: number;
  readonly notCompared: { readonly onlyOldRule: number; readonly newRulesFailed: number };
  readonly pairs: readonly Pair[];
  /** The newest first. */
  readonly disagreements: readonly Disagreement[];
  /** There are disagreements that the list does not show. */
  readonly hasMore: boolean;
}

/** The call of the fraud service. It keeps nothing, because it lives longer than a login. */
@Service()
export class ComparisonApi {
  private readonly http = inject(HttpClient);

  read(): Observable<ComparisonResult> {
    return this.http.get<ComparisonResult>('/api/fraud/comparison');
  }
}
