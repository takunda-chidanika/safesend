import { Component, computed, inject } from '@angular/core';
import { readableProblem } from '../../core/problem';
import { AmountPipe } from '../../shared/amount-pipe';
import { Loading } from '../../shared/loading';
import { ProblemBox } from '../../shared/problem-box';
import { RecentPayments } from './recent-payments';
import { SendMoney } from './send-money';
import { Updates } from './updates';

@Component({
  imports: [AmountPipe, Loading, ProblemBox, RecentPayments, SendMoney],
  providers: [Updates],
  selector: 'app-payments',
  styleUrl: './payments.scss',
  templateUrl: './payments.html',
})
export class Payments {
  protected readonly updates = inject(Updates);
  protected readonly problem = computed(() => {
    const problem = this.updates.problem();
    return problem ? readableProblem(problem) : '';
  });
}
