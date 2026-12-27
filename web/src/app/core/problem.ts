import { HttpErrorResponse } from '@angular/common/http';
import { LoginEnded, LoginNotRenewed } from './session';

const UNKNOWN = 'Something went wrong. Try again in a moment.';
const NO_ANSWER =
  'SafeSend did not answer properly. If you were sending something, it may already have gone through. ' +
  'Check that first, then try again.';

/** Turns any error of a call into one or two sentences that say what to do. */
export function readableProblem(error: unknown): string {
  if (error instanceof LoginEnded || error instanceof LoginNotRenewed) return error.message;
  if (!(error instanceof HttpErrorResponse)) return UNKNOWN;

  // From 500 on, and for 401 and 429, the API's own text is meant for programs.
  switch (error.status) {
    case 0:
      return 'No connection to SafeSend. Check your connection, then try again.';
    case 401:
      return new LoginEnded().message;
    case 429: {
      const seconds = error.headers.get('Retry-After') ?? '';
      const time = /^\d+$/.test(seconds) ? `${seconds} seconds` : 'a moment';
      return `Too many requests. Wait ${time}, then try again.`;
    }
    case 503:
      return 'SafeSend is not ready right now. Wait a moment, then try again.';
    case 500:
    case 502:
    case 504:
      return NO_ANSWER;
    default:
      return explanation(error.error) ?? UNKNOWN;
  }
}

/** The `detail` of a problem (RFC 9457), with the list of mistakes that our services add. */
function explanation(body: unknown): string | undefined {
  if (typeof body !== 'object' || body === null) return undefined;
  if (!('detail' in body) || typeof body.detail !== 'string' || !body.detail) return undefined;

  const errors = 'errors' in body && Array.isArray(body.errors) ? body.errors : [];
  const mistakes = errors.filter((item) => typeof item === 'string').join(', ');
  const text = body.detail.replace(/\.$/, '');
  return mistakes ? `${text}: ${mistakes}.` : `${text}.`;
}
