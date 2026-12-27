import { HttpErrorResponse } from '@angular/common/http';
import { CaseDetails, ResolveRequest } from './cases-api';

export const MAX_NOTE = 500;

/** What the case service removes around a note. JavaScript's trim() differs in a few characters. */
const SPACE = /[\p{Z}\t-\r\x1c-\x1f]/u;

/** The note as the service saves it. */
export function noteText(typed: string): string {
  let start = 0;
  let end = typed.length;
  while (start < end && SPACE.test(typed[start])) start++;
  while (end > start && SPACE.test(typed[end - 1])) end--;
  return typed.slice(start, end);
}

/** The service counts whole characters, so an emoji is 1 and not 2. */
export function noteLength(typed: string): number {
  return [...noteText(typed)].length;
}

/** What a failed attempt to decide tells us. */
export type Result =
  /** Nothing was saved because of the note, and the service says why. */
  | { readonly kind: 'bad-note'; readonly message: string }
  /** Nothing was saved. */
  | { readonly kind: 'refused' }
  /** The case already has another decision. */
  | { readonly kind: 'taken' }
  | { readonly kind: 'missing' }
  /** The decision may have been saved. Only the same request may follow. */
  | { readonly kind: 'unclear' };

/**
 * Anything that is not a clear answer of the service counts as unclear. `uncertain` says that an earlier
 * attempt was unclear. A refusal of the login then says nothing about that earlier one.
 */
export function resultOf(error: unknown, uncertain: boolean): Result {
  if (!(error instanceof HttpErrorResponse)) return { kind: 'unclear' };
  if (error.status === 409) return { kind: 'taken' };
  if (error.status === 404) return { kind: 'missing' };
  const message = error.status === 400 ? aboutNote(error.error) : undefined;
  if (message) return { kind: 'bad-note', message };
  return { kind: [400, 401, 403].includes(error.status) && !uncertain ? 'refused' : 'unclear' };
}

/** The service lists its mistakes as `note must ...`. */
function aboutNote(body: unknown): string | undefined {
  if (typeof body !== 'object' || body === null || !('errors' in body)) return undefined;
  const errors: unknown[] = Array.isArray(body.errors) ? body.errors : [];
  const found = errors.find((item) => typeof item === 'string' && item.startsWith('note '));
  return found === undefined ? undefined : `The ${found}.`;
}

/** Whether the decision of a case is the one that this person sent. */
export function savedAs(
  found: CaseDetails,
  sent: ResolveRequest,
  me: string | undefined,
): boolean {
  const status = sent.decision === 'APPROVE' ? 'APPROVED' : 'REJECTED';
  return (
    me !== undefined &&
    found.resolvedBy === me &&
    found.status === status &&
    found.note === sent.note
  );
}
