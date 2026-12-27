// The only thing that prints a run. Playwright's own messages can quote headers with a token, or an address with a
// login code. So this prints no call log and no source, and hides whatever still looks like one of those.
import { readdirSync, rmSync } from 'node:fs';
import { basename, join } from 'node:path';
import { stripVTControlCharacters } from 'node:util';

export function clean(text) {
  return stripVTControlCharacters(String(text))
    .split(/^\s*Call log:/im)[0]
    .replace(/(https?:\/\/[^\s?#"'<>]*)[?#][^\s"'<>]*/gi, '$1')
    .replace(/\b(authorization|cookie|set-cookie)\b["']?\s*[:=].*/gi, '$1 (hidden)')
    .replace(/\bbearer\b.*/gi, '(hidden)')
    .replace(/eyJ[\w.-]*/g, '(hidden)')
    .replace(/\b(code|state|session_state|password|\w*token\w*)=[^\s&"']*/gi, '(hidden)')
    .trimEnd();
}

export default class CleanReporter {
  printsToStdio = () => true;

  onBegin(config) {
    this.folders = config.projects.map(({ outputDir }) => outputDir);
  }

  onStepBegin(test, result, step) {
    if (step.category === 'test.step') this.step = step.title;
  }

  onStepEnd(test, result, step) {
    if (step.category !== 'test.step' || step.error) return;
    console.log(`ok   ${clean(step.title)} (${(step.duration / 1000).toFixed(1)} s)`);
    this.step = undefined;
  }

  onTestEnd(test, { status, errors }) {
    if (status === test.expectedStatus) return;
    console.log(`FAIL ${clean(this.step ?? test.title)}`);
    errors.forEach((error) => this.onError(error));
  }

  onError({ message, value, location }) {
    const place = location ? ` (${basename(location.file)}:${location.line})` : '';
    console.log(`\n${clean(message ?? value ?? 'unknown error')}${place}`);
  }

  onStdOut(chunk) {
    console.log(clean(chunk));
  }

  onStdErr(chunk) {
    console.log(clean(chunk));
  }

  /** Playwright always writes the original messages of a failed test to a file. Only the screenshots stay. */
  onEnd({ status, duration }) {
    for (const folder of this.folders ?? []) {
      for (const name of list(folder)) if (name.endsWith('.md')) rmSync(join(folder, name), { force: true });
    }
    console.log(`\n${status} in ${(duration / 1000).toFixed(1)} s`);
  }
}

function list(folder) {
  try {
    return readdirSync(folder, { recursive: true });
  } catch {
    return [];
  }
}
