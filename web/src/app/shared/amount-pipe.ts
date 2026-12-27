import { Pipe, PipeTransform } from '@angular/core';

/**
 * `"10000.00" | amount: 'USD'` gives `10,000.00 USD`. It only moves text, because a number would round large
 * amounts. An amount in any other form is shown as it came.
 */
@Pipe({ name: 'amount' })
export class AmountPipe implements PipeTransform {
  transform(amount: string, currency: string): string {
    const [, whole, decimals] = /^(0|[1-9]\d*)(\.\d{2})$/.exec(amount) ?? [];
    if (!whole) return `${amount} ${currency}`;
    return `${whole.replace(/\B(?=(\d{3})+$)/g, ',')}${decimals} ${currency}`;
  }
}
