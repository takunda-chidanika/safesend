import { readableCode } from '../../shared/words';

const SERVICES = new Map([
  ['WALLET', 'The wallet'],
  ['CASES', 'The case service'],
  ['FRAUD', 'The fraud check'],
]);

// The codes of contracts/README.md.
const REASONS = new Map([
  ['UNREADABLE_EVENT', 'could not read an event'],
  ['UNKNOWN_TRANSFER', 'got an event about a payment it does not know'],
  ['DETAILS_DO_NOT_MATCH', 'got an event whose details do not match what it saved'],
  ['EVENT_ID_REUSED', 'got an event with an ID that was already used'],
]);

const STATUSES = new Map([
  ['OPEN', 'Open'],
  ['SENDING', 'Being sent'],
  ['SENT', 'Sent again'],
]);

export function eventText(service: string, reason: string): string {
  const who = SERVICES.get(service) ?? readableCode(service);
  const what = REASONS.get(reason) ?? `set an event aside: ${readableCode(reason)}`;
  return `${who} ${what}`;
}

export function statusText(status: string): string {
  return STATUSES.get(status) ?? readableCode(status);
}
