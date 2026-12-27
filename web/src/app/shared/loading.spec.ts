import { inputBinding } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Loading } from './loading';

describe('Loading', () => {
  it('says once what is loading', async () => {
    const fixture = TestBed.createComponent(Loading, {
      bindings: [inputBinding('label', () => 'Loading your accounts...')],
    });
    await fixture.whenStable();
    const element = fixture.nativeElement as HTMLElement;

    expect(element.querySelector('[role=status]')?.textContent).toBe('Loading your accounts...');
    // Screen readers would otherwise report the bar as a second progress sign.
    expect(element.querySelector('mat-progress-bar')?.getAttribute('aria-hidden')).toBe('true');
  });
});
