import { BreakpointObserver } from '@angular/cdk/layout';
import {
  afterNextRender,
  Component,
  computed,
  ElementRef,
  inject,
  Injector,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { MatButton, MatIconButton } from '@angular/material/button';
import { MatIcon } from '@angular/material/icon';
import { MatSidenav, MatSidenavContainer, MatSidenavContent } from '@angular/material/sidenav';
import { MatToolbar } from '@angular/material/toolbar';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter, map, skip } from 'rxjs';
import { Session } from './core/session';
import { OpenProblems } from './features/problems/open-problems';

@Component({
  imports: [
    MatButton,
    MatIcon,
    MatIconButton,
    MatSidenav,
    MatSidenavContainer,
    MatSidenavContent,
    MatToolbar,
    RouterLink,
    RouterLinkActive,
    RouterOutlet,
  ],
  selector: 'app-root',
  styleUrl: './app.scss',
  templateUrl: './app.html',
})
export class App {
  private readonly injector = inject(Injector);
  private readonly content = viewChild.required<string, ElementRef<HTMLElement>>('content', {
    read: ElementRef,
  });

  protected readonly session = inject(Session);
  protected readonly openProblems = inject(OpenProblems);
  protected readonly phone = toSignal(
    inject(BreakpointObserver)
      .observe('(max-width: 767px)')
      .pipe(map((result) => result.matches)),
    { initialValue: false },
  );
  protected readonly menuOpen = signal(false);
  protected readonly menuVisible = computed(() => !this.phone() || this.menuOpen());

  constructor() {
    this.openProblems.watch();
    inject(Router)
      .events.pipe(
        filter((event) => event instanceof NavigationEnd),
        // The browser itself announces the first page.
        skip(1),
        takeUntilDestroyed(),
      )
      .subscribe(() => {
        this.menuOpen.set(false);
        afterNextRender(() => this.focusHeading(), { injector: this.injector });
      });
  }

  /** Screen readers then read the new page, and the Tab key goes on from there. */
  protected focusHeading(): void {
    const heading = this.content().nativeElement.querySelector('h1');
    heading?.setAttribute('tabindex', '-1');
    heading?.focus();
  }
}
