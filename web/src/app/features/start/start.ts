import { Component, inject } from '@angular/core';
import { MatButton } from '@angular/material/button';
import { Session } from '../../core/session';

@Component({
  imports: [MatButton],
  selector: 'app-start',
  templateUrl: './start.html',
})
export class Start {
  protected readonly session = inject(Session);
}
