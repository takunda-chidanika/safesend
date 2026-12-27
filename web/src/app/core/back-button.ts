/** The Back button can bring back a page with everything that was on it, also after a logout. */
export function reloadAfterBackButton(page: EventTarget, reload: () => void): void {
  page.addEventListener('pageshow', (event) => {
    if ((event as PageTransitionEvent).persisted) reload();
  });
}
