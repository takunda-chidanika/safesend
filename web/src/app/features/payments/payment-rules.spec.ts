import { amountMistake, recipientMistake, toAmount } from './payment-rules';

describe('toAmount', () => {
  it.each([
    ['100', '100.00'],
    ['100.5', '100.50'],
    ['100.50', '100.50'],
    ['0.01', '0.01'],
    ['0.1', '0.10'],
    [' 7 ', '7.00'],
    // Numbers would turn these into 0.29 * 100 = 28.999... or round them.
    ['0.29', '0.29'],
    ['9999999999999.99', '9999999999999.99'],
    ['9999999999999', '9999999999999.00'],
  ])('turns "%s" into %s', (typed, amount) => {
    expect(toAmount(typed)).toBe(amount);
    expect(amountMistake(typed)).toBeUndefined();
  });

  it.each([
    ['', 'Enter an amount'],
    ['  ', 'Enter an amount'],
    ['0', 'above zero'],
    ['0.0', 'above zero'],
    ['0.00', 'above zero'],
    ['10000000000000', 'at most 13 digits'],
    ['10000000000000.00', 'at most 13 digits'],
    ['1.005', 'such as 100.50'],
    ['100.', 'such as 100.50'],
    ['.5', 'such as 100.50'],
    ['0100', 'such as 100.50'],
    ['-5', 'such as 100.50'],
    ['+5', 'such as 100.50'],
    ['1e3', 'such as 100.50'],
    ['1,5', 'such as 100.50'],
    ['1,000.00', 'such as 100.50'],
    ['1 000', 'such as 100.50'],
    ['100 USD', 'such as 100.50'],
    ['١٠٠', 'such as 100.50'],
  ])('refuses "%s" and says why', (typed, why) => {
    expect(toAmount(typed)).toBeUndefined();
    expect(amountMistake(typed)).toContain(why);
  });
});

describe('recipientMistake', () => {
  it.each(['1000000002', '0000000000', ' 1000000002 '])('accepts "%s"', (typed) => {
    expect(recipientMistake(typed)).toBeUndefined();
  });

  it.each(['', '100000000', '10000000022', '******0002', '1000 00002', '100000000x', '١٠٠٠٠٠٠٠٠٢'])(
    'refuses "%s"',
    (typed) => {
      expect(recipientMistake(typed)).toContain('10 digits');
    },
  );
});
