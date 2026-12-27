import { Pair } from './comparison-api';
import { decidedByEach, decisionText, howOften, modeText, notComparedText, outcomeText } from './summary';

const pair = (oldDecision: string, newDecision: string, count: number): Pair => ({
  oldDecision,
  newDecision,
  count,
});
const PAIRS = [
  pair('APPROVE', 'APPROVE', 7),
  pair('APPROVE', 'REVIEW', 3),
  pair('APPROVE', 'BLOCK', 1),
  pair('REVIEW', 'APPROVE', 1),
  pair('REVIEW', 'REVIEW', 1),
  pair('REVIEW', 'BLOCK', 0),
];

describe('decisionText', () => {
  it('has a word for each decision, and shows an unknown one readably', () => {
    expect(['APPROVE', 'REVIEW', 'BLOCK', 'ASK_AGAIN'].map(decisionText)).toEqual([
      'Approve',
      'Review',
      'Block',
      'Ask again (ASK_AGAIN)',
    ]);
  });
});

describe('decidedByEach', () => {
  it('counts what each set of rules decided, and each adds up to all compared payments', () => {
    const groups = decidedByEach(PAIRS, 13);
    expect(groups.map(({ decision, bars }) => [decision, ...bars.map((bar) => bar.count)])).toEqual([
      ['Approve', 11, 8],
      ['Review', 2, 4],
      ['Block', 0, 1],
    ]);
    for (const side of [0, 1]) {
      expect(groups.reduce((sum, group) => sum + group.bars[side].count, 0)).toBe(13);
    }
  });

  it('names both sides in words', () => {
    const [{ bars }] = decidedByEach(PAIRS, 13);
    expect(bars.map(({ side, label }) => [side, label])).toEqual([
      ['old', 'Old rule'],
      ['new', 'New rules'],
    ]);
  });

  it('does not lose an unknown decision', () => {
    const groups = decidedByEach([...PAIRS, pair('APPROVE', 'ASK_AGAIN', 2)], 15);
    expect(groups.at(-1)?.decision).toBe('Ask again (ASK_AGAIN)');
    expect(groups.at(-1)?.bars.map((bar) => bar.count)).toEqual([0, 2]);
    expect(groups[0].bars[0].count).toBe(13);
  });
});

describe('howOften', () => {
  it('shows all pairs in the order of the service, also those that never occurred', () => {
    expect(howOften(PAIRS, 13).map(({ label, count }) => [label, count])).toEqual([
      ['Both: Approve', 7],
      ['Old rule: Approve. New rules: Review', 3],
      ['Old rule: Approve. New rules: Block', 1],
      ['Old rule: Review. New rules: Approve', 1],
      ['Both: Review', 1],
      ['Old rule: Review. New rules: Block', 0],
    ]);
  });

  it.each([
    [0, 13, 0],
    [13, 13, 100],
    [1, 4, 25],
    // Otherwise one payment of very many would look like none.
    [1, 100_000, 1],
    [0, 0, 0],
  ])('%d of %d is a bar of %d percent', (count, compared, width) => {
    expect(howOften([pair('REVIEW', 'BLOCK', count)], compared)[0].width).toBe(width);
  });
});

describe('modeText', () => {
  it('says that nothing is stopped while the new rules only watch', () => {
    expect(modeText('SHADOW')).toBe(
      'The old rule decides. The new rules only watch, so they stop no payment.',
    );
  });

  it.each([
    ['LIVE', 'The new rules decide.'],
    ['LEGACY', 'Only the old rule runs.'],
    ['TRIAL_RUN', 'Trial run (TRIAL_RUN)'],
  ])('explains %s', (mode, expected) => {
    expect(modeText(mode)).toContain(expected);
  });
});

describe('notComparedText', () => {
  it.each([
    [0, 0, undefined],
    [
      80,
      2,
      '82 payments could not be compared. For 80, only the old rule was running. For 2, the new rules failed, so the old rule decided alone.',
    ],
    [1, 0, '1 payment could not be compared, because only the old rule was running.'],
    [
      0,
      1200,
      '1,200 payments could not be compared, because the new rules failed. The old rule decided alone.',
    ],
  ])('%d only old and %d failed', (onlyOldRule, newRulesFailed, expected) => {
    expect(notComparedText({ onlyOldRule, newRulesFailed })).toBe(expected);
  });
});

describe('outcomeText', () => {
  const outcome = (mode: string, newDecision: string, finalDecision: string) =>
    outcomeText({ mode, newDecision, finalDecision });

  it('never says that the new rules stopped a payment in SHADOW', () => {
    expect(outcome('SHADOW', 'BLOCK', 'APPROVE')).toEqual({
      what: 'Not stopped',
      why: 'The old rule decided. The new rules only watched.',
    });
    expect(outcome('SHADOW', 'APPROVE', 'REVIEW').what).toBe('Held for a person');
  });

  it('says that the new rules decided in LIVE', () => {
    expect(outcome('LIVE', 'BLOCK', 'BLOCK')).toEqual({
      what: 'Stopped',
      why: 'The new rules decided.',
    });
  });

  it('says when the safeguard held a payment that the new rules would approve', () => {
    expect(outcome('LIVE', 'APPROVE', 'REVIEW')).toEqual({
      what: 'Held for a person',
      why: 'The safeguard for large payments decided, not the new rules.',
    });
  });

  it('claims nothing about an unknown mode or decision', () => {
    expect(outcome('TRIAL', 'BLOCK', 'ASK_AGAIN')).toEqual({
      what: 'Ask again (ASK_AGAIN)',
      why: 'Decided in the mode TRIAL.',
    });
  });
});
