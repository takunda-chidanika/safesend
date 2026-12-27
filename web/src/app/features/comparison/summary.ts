import { readableCode } from '../../shared/words';
import { ComparisonResult, Disagreement, Pair } from './comparison-api';

const DECISIONS = new Map([
  ['APPROVE', 'Approve'],
  ['REVIEW', 'Review'],
  ['BLOCK', 'Block'],
]);

export function decisionText(decision: string): string {
  return DECISIONS.get(decision) ?? readableCode(decision);
}

/** `1 payment`, `1,200 payments`. */
export function payments(count: number): string {
  return `${count.toLocaleString('en-US')} ${count === 1 ? 'payment' : 'payments'}`;
}

/** The length in percent. A bar that stands for something is never too short to see. */
function width(count: number, compared: number): number {
  return count && Math.max(1, (100 * count) / compared);
}

/** What each set of rules decided on its own, one group for each decision. */
export function decidedByEach(pairs: readonly Pair[], compared: number) {
  const decisions = new Set(DECISIONS.keys());
  for (const { oldDecision, newDecision } of pairs) decisions.add(oldDecision).add(newDecision);

  const count = (side: 'oldDecision' | 'newDecision', decision: string) =>
    pairs.reduce((sum, pair) => (pair[side] === decision ? sum + pair.count : sum), 0);
  return [...decisions].map((decision) => {
    const old = count('oldDecision', decision);
    const fresh = count('newDecision', decision);
    return {
      decision: decisionText(decision),
      bars: [
        { side: 'old', label: 'Old rule', count: old, width: width(old, compared) },
        { side: 'new', label: 'New rules', count: fresh, width: width(fresh, compared) },
      ],
    };
  });
}

/** How often each pair of decisions occurred. */
export function howOften(pairs: readonly Pair[], compared: number) {
  return pairs.map(({ oldDecision, newDecision, count }) => ({
    label:
      oldDecision === newDecision
        ? `Both: ${decisionText(oldDecision)}`
        : `Old rule: ${decisionText(oldDecision)}. New rules: ${decisionText(newDecision)}`,
    count,
    width: width(count, compared),
  }));
}

const MODES = new Map([
  // Not "stopped": some payments may have been decided earlier, while the new rules did decide.
  ['SHADOW', 'The old rule decides. The new rules only watch, so they stop no payment.'],
  [
    'LIVE',
    'The new rules decide. The old rule only watches, with one safeguard: what it would send to a person ' +
      'is never approved without one.',
  ],
  ['LEGACY', 'Only the old rule runs. The new rules do not even watch, so nothing new is compared.'],
]);

export function modeText(mode: string): string {
  return MODES.get(mode) ?? `This page does not know the mode that runs: ${readableCode(mode)}.`;
}

export function notComparedText({
  onlyOldRule,
  newRulesFailed,
}: ComparisonResult['notCompared']): string | undefined {
  const all = onlyOldRule + newRulesFailed;
  if (!all) return undefined;
  const start = `${payments(all)} could not be compared`;
  if (!newRulesFailed) return `${start}, because only the old rule was running.`;
  if (!onlyOldRule) return `${start}, because the new rules failed. The old rule decided alone.`;
  return (
    `${start}. For ${onlyOldRule.toLocaleString('en-US')}, only the old rule was running. ` +
    `For ${newRulesFailed.toLocaleString('en-US')}, the new rules failed, so the old rule decided alone.`
  );
}

// "Not stopped" and not "approved" or "sent", because fraud does not know how the payment ended.
const OUTCOMES = new Map([
  ['APPROVE', 'Not stopped'],
  ['REVIEW', 'Held for a person'],
  ['BLOCK', 'Stopped'],
]);

/** What the fraud check did with the payment, and which rules decided that. */
export function outcomeText({
  mode,
  newDecision,
  finalDecision,
}: Pick<Disagreement, 'mode' | 'newDecision' | 'finalDecision'>): { what: string; why: string } {
  return {
    what: OUTCOMES.get(finalDecision) ?? readableCode(finalDecision),
    why: decidedBy(mode, newDecision === finalDecision),
  };
}

function decidedBy(mode: string, asTheNewRules: boolean): string {
  if (mode === 'SHADOW') return 'The old rule decided. The new rules only watched.';
  if (mode !== 'LIVE') return `Decided in the mode ${mode}.`;
  return asTheNewRules
    ? 'The new rules decided.'
    : 'The safeguard for large payments decided, not the new rules.';
}
