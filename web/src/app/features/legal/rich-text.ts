import { Component, input } from '@angular/core';
import { RichText } from './legal-text';

/** Shows text with bold and code parts. Everything is plain text to the browser, never HTML. */
@Component({
  selector: 'app-rich-text',
  template: `
    @for (part of text(); track $index) {
      @switch (part.style) {
        @case ('bold') {
          <strong>{{ part.text }}</strong>
        }
        @case ('code') {
          <code>{{ part.text }}</code>
        }
        @default {
          <ng-container>{{ part.text }}</ng-container>
        }
      }
    }
  `,
})
export class RichTextView {
  readonly text = input.required<RichText>();
}
