// The same rules as TransferRequest in the wallet, which checks them again. Here they only explain a mistake
// before anything is sent. An amount stays text all the way, because a number could change it.

/** `100` gives `100.00`, and `100.5` gives `100.50`. Nothing if the wallet would refuse the amount. */
export function toAmount(typed: string): string | undefined {
  const [, whole, decimals = ''] = /^(0|[1-9][0-9]{0,12})(?:[.]([0-9]{1,2}))?$/.exec(typed.trim()) ?? [];
  if (!whole) return undefined;
  const amount = `${whole}.${decimals.padEnd(2, '0')}`;
  return amount === '0.00' ? undefined : amount;
}

export function amountMistake(typed: string): string | undefined {
  const text = typed.trim();
  if (toAmount(text)) return undefined;
  if (!text) return 'Enter an amount.';
  if (/^0([.]0{1,2})?$/.test(text)) return 'The amount must be above zero.';
  if (/^[1-9][0-9]{13,}([.][0-9]{1,2})?$/.test(text)) {
    return 'The amount can have at most 13 digits before the point.';
  }
  return 'Enter only digits, and a point for cents, such as 100.50.';
}

export function recipientMistake(typed: string): string | undefined {
  return /^[0-9]{10}$/.test(typed.trim()) ? undefined : 'Enter an account number with 10 digits.';
}
