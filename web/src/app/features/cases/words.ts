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
