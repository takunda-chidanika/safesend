import { Component, computed, inject } from '@angular/core';
import { rxResource, toSignal } from '@angular/core/rxjs-interop';
import { MatButton } from '@angular/material/button';
import { ActivatedRoute } from '@angular/router';
import { readableProblem } from '../../core/problem';
import { LegalFile, LegalFiles } from './legal-files';
import { RichTextView } from './rich-text';

@Component({
  imports: [MatButton, RichTextView],
  selector: 'app-legal-page',
  styleUrl: './legal-page.scss',
  templateUrl: './legal-page.html',
})
export class LegalPage {
  private readonly files = inject(LegalFiles);
  private readonly data = toSignal(inject(ActivatedRoute).data, { requireSync: true });

  protected readonly heading = computed<string>(() => this.data()['heading']);
  protected readonly blocks = rxResource({
    params: (): LegalFile => this.data()['file'],
    stream: ({ params }) => this.files.read(params),
  });
  protected readonly problem = computed(() => {
    const error = this.blocks.error();
    // Angular wraps what is not an Error itself, and an answer with a status is one of those.
    return error && readableProblem(error.cause ?? error);
  });
}
