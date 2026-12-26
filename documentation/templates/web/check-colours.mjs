// Fails when a colour is written down outside the theme. Needs Node 22 or later.
import { globSync, readFileSync } from 'node:fs';

const THEME = 'src/theme/_theme.scss';
const COLOUR =
  /(?<!href=["']|&)#[0-9a-f]{3,8}\b(?=[^'"]*[;,)]|\s*['"`])|\b(?:rgb|hsl|oklch)a?\(|:\s*(?:white|black|red|green|blue|gr[ae]y)\b/i;

const mistakes = globSync('src/**/*.{ts,html,scss}')
  .filter((file) => file !== THEME)
  .flatMap((file) =>
    readFileSync(file, 'utf8')
      .split('\n')
      .flatMap((line, index) => (COLOUR.test(line) ? [`${file}:${index + 1} ${line.trim()}`] : [])),
  );

if (mistakes.length > 0) {
  console.error(`Use the variables of ${THEME} instead of these colours:\n${mistakes.join('\n')}`);
  process.exit(1);
}
