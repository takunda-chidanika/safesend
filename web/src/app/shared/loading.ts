import { Component, input } from '@angular/core';
import { MatProgressBar } from '@angular/material/progress-bar';

/** Something is on its way. Screen readers hear the label once, and nothing about the moving bar. */
@Component({
  imports: [MatProgressBar],
  selector: 'app-loading',
  template: `
    <p role="status">{{ label() }}</p>
    <mat-progress-bar mode="indeterminate" aria-hidden="true" />
  `,
})
export class Loading {
  readonly label = input.required<string>();
}
