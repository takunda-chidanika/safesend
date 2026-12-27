import { Component, inject } from '@angular/core';
import { MatButton } from '@angular/material/button';
import {
  MAT_DIALOG_DATA,
  MatDialogActions,
  MatDialogContent,
  MatDialogRef,
  MatDialogTitle,
} from '@angular/material/dialog';

export interface Question {
  readonly title: string;
  readonly text: readonly string[];
  readonly no: string;
  readonly yes: string;
}

/** Asks before something that cannot be undone. Closes with true only for a clear yes. */
@Component({
  imports: [MatButton, MatDialogActions, MatDialogContent, MatDialogTitle],
  selector: 'app-ask',
  template: `
    <h2 matDialogTitle>{{ question.title }}</h2>
    <mat-dialog-content id="question">
      @for (line of question.text; track $index) {
        <p>{{ line }}</p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <!-- The first button gets the focus, so that a held Enter key does no harm. -->
      <button matButton type="button" (click)="dialog.close(false)">{{ question.no }}</button>
      <button matButton="filled" type="button" (click)="agree($event)">{{ question.yes }}</button>
    </mat-dialog-actions>
  `,
})
export class Ask {
  protected readonly dialog = inject<MatDialogRef<Ask, boolean>>(MatDialogRef);
  protected readonly question = inject<Question>(MAT_DIALOG_DATA);

  /** The second click of a double click on the page can land here. It is not an answer. */
  protected agree(click: MouseEvent): void {
    if (click.detail < 2) this.dialog.close(true);
  }
}
