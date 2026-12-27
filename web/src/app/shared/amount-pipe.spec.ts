import { AmountPipe } from './amount-pipe';

describe('AmountPipe', () => {
  const pipe = new AmountPipe();

  it.each([
    ['0.00', '0.00 USD'],
    ['0.05', '0.05 USD'],
    ['999.99', '999.99 USD'],
    ['1000.00', '1,000.00 USD'],
    ['10000.00', '10,000.00 USD'],
    ['123456.78', '123,456.78 USD'],
    // A number could not hold this one exactly.
    ['9999999999999999.99', '9,999,999,999,999,999.99 USD'],
  ])('shows %s as %s', (amount, expected) => {
    expect(pipe.transform(amount, 'USD')).toBe(expected);
  });

  it.each(['', '1000', '1000.5', '1000.123', '01000.00', '-1000.00', '1e3', '1,000.00', 'abcd'])(
    'leaves the unexpected text "%s" as it is',
    (amount) => {
      expect(pipe.transform(amount, 'USD')).toBe(`${amount} USD`);
    },
  );
});
