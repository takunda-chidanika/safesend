/** For Angular's date pipe: local time, with the time zone. */
export const TIME = 'd MMM y, HH:mm:ss z';

// Without the limits of the rules, because those belong to the fraud service and can change there.
const REASONS = new Map([
  ['NEW_RECIPIENT', 'The sender has never paid this account before'],
  ['HIGH_VELOCITY', 'Unusually many payments in a few minutes'],
  ['AMOUNT_UNUSUAL', "Much more than the sender's average payment"],
  ['NEW_ACCOUNT_LARGE', 'A large amount from a sender with few payments so far'],
  ['JUST_UNDER_LIMIT', 'Several payments just under the limit within a day'],
  // The only reason of the old rule.
  ['AMOUNT_AT_OR_OVER_LIMIT', 'The amount is at or over the limit'],
]);

/** The list of codes is open, so a new one is shown with its own words. */
export function reasonText(code: string): string {
  return REASONS.get(code) ?? readableCode(code);
}

/** `SHARED_DEVICE` gives `Shared device (SHARED_DEVICE)`. */
export function readableCode(code: string): string {
  const words = code.replaceAll('_', ' ').toLowerCase();
  return `${words.charAt(0).toUpperCase()}${words.slice(1)} (${code})`;
}
