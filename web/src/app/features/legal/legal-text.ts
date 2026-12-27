export interface TextPart {
  readonly text: string;
  readonly style?: 'bold' | 'code';
}
export type RichText = readonly TextPart[];

export type LegalBlock =
  | { readonly kind: 'heading' | 'paragraph'; readonly text: RichText }
  | { readonly kind: 'list'; readonly start: number; readonly items: readonly RichText[] }
  | {
      readonly kind: 'table';
      readonly head: readonly RichText[];
      readonly rows: readonly (readonly RichText[])[];
    };

/**
 * Reads the few Markdown forms that the legal files use. The result is plain data, so the page shows
 * it as text and nothing in a file can become HTML. The page has its own title, so `#` is left out.
 */
export function parseLegalText(markdown: string): LegalBlock[] {
  return markdown
    .replaceAll('\r\n', '\n')
    .split(/\n\s*\n/)
    .flatMap((part) => part.trim().split(/\n(?=#)|(?<=^#.*)\n/))
    .filter((part) => part !== '' && !part.startsWith('# '))
    .map(parseBlock);
}

function parseBlock(part: string): LegalBlock {
  if (part.startsWith('## ')) return { kind: 'heading', text: parseText(part.slice(3)) };

  const lines = part.split('\n');
  if (lines.every((line) => /^\d+\. /.test(line))) {
    return {
      kind: 'list',
      start: parseInt(part, 10),
      items: lines.map((line) => parseText(line.replace(/^\d+\. /, ''))),
    };
  }
  if (lines.length > 2 && lines.every((line) => /^\|.*\|$/.test(line))) {
    const [head, , ...rows] = lines.map((line) =>
      line
        .slice(1, -1)
        .split('|')
        .map((cell) => parseText(cell.trim())),
    );
    return { kind: 'table', head, rows };
  }
  return { kind: 'paragraph', text: parseText(lines.join(' ')) };
}

function parseText(text: string): RichText {
  return text
    .split(/(\*\*.+?\*\*|`.+?`)/)
    .filter((part) => part !== '')
    .map((part): TextPart => {
      if (/^\*\*.+\*\*$/.test(part)) return { text: part.slice(2, -2), style: 'bold' };
      if (/^`.+`$/.test(part)) return { text: part.slice(1, -1), style: 'code' };
      return { text: part };
    });
}
