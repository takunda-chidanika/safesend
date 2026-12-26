// Runs the colour check on small throwaway projects. Needs Node 22 or later.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const CHECK = fileURLToPath(new URL('check-colours.mjs', import.meta.url));
const THEME = { 'src/theme/_theme.scss': '$navy: #023448;' };

function check(files) {
  const folder = mkdtempSync(join(tmpdir(), 'check-colours-'));
  try {
    for (const [name, content] of Object.entries(files)) {
      mkdirSync(dirname(join(folder, name)), { recursive: true });
      writeFileSync(join(folder, name), content);
    }
    return spawnSync(process.execPath, [CHECK], { cwd: folder, encoding: 'utf8' });
  } finally {
    rmSync(folder, { recursive: true });
  }
}

const REJECTED = [
  ['scss', '.a { color: #fff; }'],
  ['scss', '.a { color: #fff }'],
  ['scss', '  color: #ff0000'],
  ['scss', '    #ff000080,'],
  ['scss', '.a { border: 1px solid black }'],
  ['scss', '.a { background-color: White; }'],
  ['scss', '$text: white;'],
  ['scss', '.a { color: rgb(0 0 0); }'],
  ['scss', '.a { color: rgba(0, 0, 0, 0.5); }'],
  ['scss', '.a { color: hsl(0 0% 0%); }'],
  ['scss', '.a { color: oklch(50% 0 0); }'],
  ['ts', "const c = { line: '#ff0000' };"],
  ['ts', "const c = { color: 'white' };"],
  ['ts', '    color: #fff;'],
  ['ts', '    border: 1px solid #fff'],
  ['html', '<p style="color:#ff0000">x</p>'],
  ['html', '<path fill="white" />'],
  ['html', '<path fill="#fff" />'],
  ['html', `<p [style.color]="'red'">x</p>`],
];

const ACCEPTED = [
  ['scss', '.a { color: var(--safesend-white); }'],
  ['scss', '.a { white-space: nowrap; }'],
  ['scss', '.a { background: url(black.png); }'],
  ['scss', '#add { margin: 0; }'],
  ['ts', 'this.#add(item);'],
  ['ts', 'const f = (item: Item) => this.#add(item);'],
  ['ts', '  #add = 1;'],
  ['ts', '  readonly #add = signal(1);'],
  ['ts', '  #add: string;'],
  ['ts', '  #add(item) {'],
  ['ts', '// Green means go, red means stop.'],
  ['html', '<button #add (click)="save()">'],
  ['html', '<input [value]="a ? b : c" #add />'],
  ['html', '    #add'],
  ['html', '<a href="#fade">Next</a>'],
  ['html', '<a href="/help#fade">Help</a>'],
  ['html', '<p>a&#8203;b</p>'],
  ['html', '<p>Status: red means blocked, white is empty.</p>'],
];

for (const [type, line] of REJECTED) {
  test(`rejects ${type}: ${line.trim()}`, () => {
    const result = check({ ...THEME, [`src/app/page.${type}`]: `\n${line}\n` });
    assert.equal(result.status, 1);
    assert.ok(result.stderr.includes(`src/app/page.${type}:2 ${line.trim()}`), result.stderr);
  });
}

for (const [type, line] of ACCEPTED) {
  test(`accepts ${type}: ${line.trim()}`, () => {
    const result = check({ ...THEME, [`src/app/page.${type}`]: `\n${line}\n` });
    assert.equal(result.status, 0, result.stderr);
  });
}

test('fails without source files', () => {
  const result = check(THEME);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /No source files were found/);
});

test('fails without the theme file', () => {
  const result = check({ 'src/app/page.ts': 'const a = 1;' });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /_theme\.scss was not found/);
});
