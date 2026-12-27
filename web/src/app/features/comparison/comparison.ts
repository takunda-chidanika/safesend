import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, computed, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { MatButton } from '@angular/material/button';
import { map } from 'rxjs';
import { readableProblem } from '../../core/problem';
import { AmountPipe } from '../../shared/amount-pipe';
import { Loading } from '../../shared/loading';
import { ProblemBox } from '../../shared/problem-box';
import { reasonText, TIME } from '../../shared/words';
import { ComparisonApi, ComparisonResult } from './comparison-api';
import {
  decidedByEach,
  decisionText,
  howOften,
  modeText,
  notComparedText,
  outcomeText,
  payments,
} from './summary';

/** Where the old rule and the new rules differ. Like the cases, only the button loads it again. */
@Component({
  imports: [AmountPipe, DatePipe, DecimalPipe, Loading, MatButton, ProblemBox],
  selector: 'app-comparison',
  styleUrls: ['../../shared/list.scss', './comparison.scss'],
  templateUrl: './comparison.html',
})
export class Comparison {
  private readonly api = inject(ComparisonApi);

  protected readonly time = TIME;
  protected readonly payments = payments;
  protected readonly result = rxResource({
    stream: () => this.api.read().pipe(map((result) => inWords(result, new Date()))),
  });
  protected readonly problem = computed(() => {
    const error = this.result.error();
    // Angular wraps what is not an Error itself, and an answer with a status is one of those.
    return error && readableProblem(error.cause ?? error);
  });
}

function inWords(result: ComparisonResult, loadedAt: Date) {
  const { mode, total, compared, agreed, pairs, hasMore } = result;
  return {
    mode,
    total,
    compared,
    agreed,
    differ: compared - agreed,
    hasMore,
    loadedAt,
    modeText: modeText(mode),
    notCompared: notComparedText(result.notCompared),
    decided: decidedByEach(pairs, compared),
    pairs: howOften(pairs, compared),
    rows: result.disagreements.map((row) => ({
      ...row,
      oldText: decisionText(row.oldDecision),
      newText: decisionText(row.newDecision),
      reasons: row.newReasons.map(reasonText),
      outcome: outcomeText(row),
    })),
  };
}
