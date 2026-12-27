import { inputBinding, outputBinding } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ProblemBox } from './problem-box';

describe('ProblemBox', () => {
  const show = async (canRetry: boolean, retry = () => {}) => {
    const fixture = TestBed.createComponent(ProblemBox, {
      bindings: [
        inputBinding('message', () => 'No connection <b>here</b>.'),
        inputBinding('canRetry', () => canRetry),
        outputBinding('retry', retry),
      ],
    });
    await fixture.whenStable();
    return fixture.nativeElement as HTMLElement;
  };

  it('announces the message, as text only', async () => {
    const box = await show(false);
    expect(box.querySelector('[role=alert]')?.textContent).toBe('No connection <b>here</b>.');
    expect(box.querySelector('button')).toBeNull();
  });

  it('offers to try again', async () => {
    const retry = vi.fn();
    const button = (await show(true, retry)).querySelector('button');
    expect(button?.textContent.trim()).toBe('Try again');
    button?.click();
    expect(retry).toHaveBeenCalledTimes(1);
  });
});
