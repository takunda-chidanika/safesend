import { heldFor, reasonText, statusText } from './words';

describe('reasonText', () => {
  it('explains a known code', () => {
    expect(reasonText('NEW_RECIPIENT')).toBe('The sender has never paid this account before');
  });

  it.each([
    ['SHARED_DEVICE', 'Shared device (SHARED_DEVICE)'],
    ['constructor', 'Constructor (constructor)'],
    ['X', 'X (X)'],
  ])('shows the unknown code %s readably', (code, expected) => {
    expect(reasonText(code)).toBe(expected);
  });
});

describe('statusText', () => {
  it('has a word for each status, and shows an unknown one as it is', () => {
    expect(['OPEN', 'APPROVED', 'REJECTED', 'PARKED'].map(statusText)).toEqual([
      'Open',
      'Approved',
      'Rejected',
      'PARKED',
    ]);
  });
});

describe('heldFor', () => {
  it.each([
    // The clocks of the browser and the service can differ a little.
    ['2026-12-27T12:00:30Z', 'less than a minute'],
    ['2026-12-27T11:59:01Z', 'less than a minute'],
    ['2026-12-27T11:59:00Z', '1 minute'],
    ['2026-12-27T11:00:01Z', '59 minutes'],
    ['2026-12-27T11:00:00Z', '1 hour'],
    ['2026-12-27T09:45:00.123456Z', '2 hours 14 minutes'],
    ['2026-12-26T12:00:00Z', '1 day'],
    ['2026-12-20T09:00:00Z', '7 days 3 hours'],
  ])('since %s is %s', (since, expected) => {
    expect(heldFor(since, new Date('2026-12-27T12:00:00Z'))).toBe(expected);
  });
});
