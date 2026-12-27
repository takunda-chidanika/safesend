import { DatePipe } from '@angular/common';
import { Component, computed, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { MatButton } from '@angular/material/button';
import { RouterLink } from '@angular/router';
import { map } from 'rxjs';
import { readableProblem } from '../../core/problem';
import { AmountPipe } from '../../shared/amount-pipe';
import { Loading } from '../../shared/loading';
import { ProblemBox } from '../../shared/problem-box';
import { reasonText, TIME } from '../../shared/words';
import { CasesApi } from './cases-api';
import { heldFor } from './words';

/** The open cases. Only the button loads them again: a timer would keep an unattended login alive. */
@Component({
  imports: [AmountPipe, DatePipe, Loading, MatButton, ProblemBox, RouterLink],
  selector: 'app-cases',
  styleUrl: '../../shared/list.scss',
  templateUrl: './cases.html',
})
export class Cases {
  private readonly api = inject(CasesApi);

  protected readonly time = TIME;
  protected readonly list = rxResource({
    stream: () =>
      this.api.open().pipe(
        map(({ cases, hasMore }) => {
          const loadedAt = new Date();
          const rows = cases.map((item) => ({
            ...item,
            reasons: item.reasons.map(reasonText),
            held: heldFor(item.heldSince, loadedAt),
          }));
          return { rows, hasMore, loadedAt };
        }),
      ),
  });
  protected readonly problem = computed(() => {
    const error = this.list.error();
    // Angular wraps what is not an Error itself, and an answer with a status is one of those.
    return error && readableProblem(error.cause ?? error);
  });
}
