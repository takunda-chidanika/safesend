import { booleanAttribute, Component, input, output } from '@angular/core';
import { MatButton } from '@angular/material/button';

/** A problem in readable words. With `canRetry` it has a button to try again. */
@Component({
  imports: [MatButton],
  selector: 'app-problem-box',
  template: `
    <p class="error-banner" role="alert">{{ message() }}</p>
    @if (canRetry()) {
      <p><button matButton type="button" (click)="retry.emit()">{{ retryLabel() }}</button></p>
    }
  `,
})
export class ProblemBox {
  readonly message = input.required<string>();
  readonly canRetry = input(false, { transform: booleanAttribute });
  /** Other words, if the page has another "Try again" for something else. */
  readonly retryLabel = input('Try again');
  readonly retry = output();
}
