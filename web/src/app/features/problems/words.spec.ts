import { eventText, statusText } from './words';

describe('words of the set-aside events', () => {
  it.each([
    ['WALLET', 'UNREADABLE_EVENT', 'The wallet could not read an event'],
    ['CASES', 'UNKNOWN_TRANSFER', 'The case service got an event about a payment it does not know'],
    [
      'FRAUD',
      'DETAILS_DO_NOT_MATCH',
      'The fraud check got an event whose details do not match what it saved',
    ],
    ['WALLET', 'EVENT_ID_REUSED', 'The wallet got an event with an ID that was already used'],
  ])('says for %s and %s "%s"', (service, reason, text) => {
    expect(eventText(service, reason)).toBe(text);
  });

  it('shows a service and a reason that it does not know', () => {
    expect(eventText('LEDGER', 'UNREADABLE_EVENT')).toBe('Ledger (LEDGER) could not read an event');
    expect(eventText('WALLET', 'TOO_LARGE')).toBe(
      'The wallet set an event aside: Too large (TOO_LARGE)',
    );
  });

  it.each([
    ['OPEN', 'Open'],
    ['SENDING', 'Being sent'],
    ['SENT', 'Sent again'],
    ['ON_HOLD', 'On hold (ON_HOLD)'],
  ])('names the state %s "%s"', (status, text) => {
    expect(statusText(status)).toBe(text);
  });
});
