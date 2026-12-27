// Fails the build when a legal text uses Markdown that the legal page would show as raw signs, or with
// wrong numbers.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { parseLegalText } from '../src/app/features/legal/legal-text.ts';

const FROM = process.env['LEGAL_DIR'] || '../legal';

const words = (blocks) =>
  blocks.flatMap((block) => {
    if (block.kind === 'list') {
      // The browser counts on from the first number.
      return block.items.flatMap((item, index) => [{ text: `${block.start + index}. ` }, ...item]);
    }
    if (block.kind === 'table') return [...block.head, ...block.rows.flat()].flat();
    return block.text;
  });

for (const [file, title] of [
  ['TERMS_OF_USE.md', 'Terms of use'],
  ['PRIVACY_NOTICE.md', 'Privacy notice'],
]) {
  test(`${file} is shown completely`, () => {
    const source = readFileSync(join(FROM, file), 'utf8');
    // The page shows this title itself.
    assert.ok(source.startsWith(`# ${title}\n`));

    const shown = words(parseLegalText(source)).map((part) => part.text);
    for (const text of shown) assert.doesNotMatch(text, /\*\*|`|^\s*[#|>]|^\s*[-*+] |\]\(/);

    const letters = (text) => text.replace(/[^\p{L}\p{N}]/gu, '');
    assert.equal(letters(title + shown.join('')), letters(source));
  });
}
