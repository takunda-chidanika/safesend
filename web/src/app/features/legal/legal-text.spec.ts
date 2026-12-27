import { parseLegalText } from './legal-text';

describe('parseLegalText', () => {
  it('reads headings, paragraphs, lists and tables', () => {
    const text = [
      '# Title',
      '',
      '**Draft.** See `LICENSE`.',
      'Same paragraph.',
      '',
      '## Part',
      '1. **One.** First',
      '2. Second',
      '',
      '| Data | Kept |',
      '|---|---|',
      '| Log | 14 days |',
    ].join('\n');

    expect(parseLegalText(text)).toEqual([
      {
        kind: 'paragraph',
        text: [
          { text: 'Draft.', style: 'bold' },
          { text: ' See ' },
          { text: 'LICENSE', style: 'code' },
          { text: '. Same paragraph.' },
        ],
      },
      { kind: 'heading', text: [{ text: 'Part' }] },
      {
        kind: 'list',
        items: [[{ text: 'One.', style: 'bold' }, { text: ' First' }], [{ text: 'Second' }]],
      },
      {
        kind: 'table',
        head: [[{ text: 'Data' }], [{ text: 'Kept' }]],
        rows: [[[{ text: 'Log' }], [{ text: '14 days' }]]],
      },
    ]);
  });

  it('leaves everything it does not know as text', () => {
    expect(parseLegalText('- a **b')).toEqual([{ kind: 'paragraph', text: [{ text: '- a **b' }] }]);
  });
});
