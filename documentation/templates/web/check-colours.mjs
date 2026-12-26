// Fails when a colour is written down outside the theme. Needs Node 22 or later.
import { existsSync, globSync, readFileSync } from 'node:fs';

const THEME = 'src/theme/_theme.scss';

const HEX = String.raw`#(?:[\da-f]{3,4}|[\da-f]{6}|[\da-f]{8})(?![\w-])`;
const NAMES = 'white|black|gr[ae]y|red|green|blue|orange|yellow|purple|pink|brown|navy|lime|gold';
const PROPERTIES = '(?:colou?r|background|border|outline|fill|stroke|shadow|decoration)[\\w-]*';

// rgb(), hsl(), oklch() and the like.
const FUNCTION = /(?<![\w.-])(?:(?:rgb|hsl)a?|hwb|(?:ok)?(?:lab|lch))\(/i;
// A named colour, only as the value of a colour property or a variable: `border: 1px solid black`.
const NAMED = new RegExp(
  String.raw`(?:${PROPERTIES}|[$]|--)[\w-]*["'\]]*\s*[:=]\s*["'\`]*(?:[^"'\`;<>{}]*[^\w"'\`;<>{}-])?(?:${NAMES})(?![\w.-])`,
  'i',
);
// In TypeScript and HTML `#add` can also be a private member, a template reference or a link, so a
// hex colour counts only as a value: after a quote, comma or bracket, or later on after a colon.
const HEX_VALUE = new RegExp(
  String.raw`(?:[:,]\s*|(?<!url)\(\s*|(?<!href=)["'\`]|:[^"'\`;<>]*\s)${HEX}`,
  'i',
);
// In a stylesheet every hex counts, except an id selector such as `#add {`.
const HEX_STYLE = new RegExp(String.raw`(?<![\w-]|url\()${HEX}(?!\s*\{)`, 'i');

function hasColour(file, line) {
  const hex = file.endsWith('.scss') ? HEX_STYLE : HEX_VALUE;
  return [FUNCTION, NAMED, hex].some((pattern) => pattern.test(line));
}

function fail(message) {
  console.error(message);
  process.exit(1);
}

const files = globSync('src/**/*.{ts,html,scss}').filter((file) => file !== THEME);

if (!existsSync(THEME)) fail(`${THEME} was not found. Run this from the web folder.`);
if (files.length === 0) fail('No source files were found in src. Run this from the web folder.');

const mistakes = files.flatMap((file) =>
  readFileSync(file, 'utf8')
    .split('\n')
    .flatMap((line, index) =>
      hasColour(file, line) ? [`${file}:${index + 1} ${line.trim()}`] : [],
    ),
);

if (mistakes.length > 0) {
  fail(`Use the variables of ${THEME} instead of these colours:\n${mistakes.join('\n')}`);
}
