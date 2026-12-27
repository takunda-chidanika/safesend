import { reasonText } from './words';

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
