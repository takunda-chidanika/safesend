import { reloadAfterBackButton } from './back-button';

describe('reloadAfterBackButton', () => {
  it.each([
    [true, 1],
    [false, 0],
  ])('with a restored page (%s) reloads %i times', (persisted, times) => {
    const page = new EventTarget();
    const reload = vi.fn();
    reloadAfterBackButton(page, reload);

    page.dispatchEvent(new PageTransitionEvent('pageshow', { persisted }));

    expect(reload).toHaveBeenCalledTimes(times);
  });
});
