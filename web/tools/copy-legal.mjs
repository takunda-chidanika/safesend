// Copies the legal texts into public/legal, so that legal/ stays the only original.
// LEGAL_DIR names another folder, for example inside a Docker build.
import { copyFileSync, mkdirSync } from 'node:fs';
import { join } from 'node:path';

const FROM = process.env['LEGAL_DIR'] || '../legal';
const TO = 'public/legal';

mkdirSync(TO, { recursive: true });
copyFileSync(join(FROM, 'TERMS_OF_USE.md'), join(TO, 'terms.md'));
copyFileSync(join(FROM, 'PRIVACY_NOTICE.md'), join(TO, 'privacy.md'));
