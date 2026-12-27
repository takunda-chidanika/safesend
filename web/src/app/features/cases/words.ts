/** For Angular's date pipe: local time, with the time zone. */
export const TIME = 'd MMM y, HH:mm:ss z';

// Without the limits of the rules, because those belong to the fraud service and can change there.
const REASONS = new Map([
  ['NEW_RECIPIENT', 'The sender has never paid this account before'],
  ['HIGH_VELOCITY', 'Unusually many payments in a few minutes'],
  ['AMOUNT_UNUSUAL', "Much more than the sender's average payment"],
  ['NEW_ACCOUNT_LARGE', 'A large amount from a sender with few payments so far'],
  ['JUST_UNDER_LIMIT', 'Several payments just under the limit within a day'],
  ['AMOUNT_AT_OR_OVER_LIMIT', 'The amount is at or over the limit'],
]);

/** The list of codes is open, so a new one is shown with its own words. */
export function reasonText(code: string): string {
  const words = code.replaceAll('_', ' ').toLowerCase();
  return REASONS.get(code) ?? `${words.charAt(0).toUpperCase()}${words.slice(1)} (${code})`;
}

const STATUSES = new Map([
  ['OPEN', 'Open'],
  ['APPROVED', 'Approved'],
  ['REJECTED', 'Rejected'],
]);

export function statusText(status: string): string {
  return STATUSES.get(status) ?? status;
}

/** The two largest units, such as `2 days 3 hours`. */
export function heldFor(since: string, now: Date): string {
  const minutes = Math.floor((now.getTime() - Date.parse(since)) / 60_000);
  if (!(minutes >= 1)) return 'less than a minute';
  const hours = Math.floor(minutes / 60);
  const days = Math.floor(hours / 24);
  if (days) return join(count(days, 'day'), count(hours % 24, 'hour'));
  return join(count(hours, 'hour'), count(minutes % 60, 'minute'));
}

function count(number: number, unit: string): string {
  return number === 0 ? '' : `${number} ${unit}${number === 1 ? '' : 's'}`;
}

function join(...parts: string[]): string {
  return parts.filter(Boolean).join(' ');
}
