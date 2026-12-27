import { HttpErrorResponse } from '@angular/common/http';
import { LoginNotRenewed } from '../../core/session';
import { CaseDetails } from './cases-api';
import { MAX_NOTE, noteLength, noteText, resultOf, savedAs } from './decision';

const answer = (status: number, error: unknown = null) => new HttpErrorResponse({ status, error });
const badNote = answer(400, {
  detail: 'The request is not valid',
  errors: ['note must not hold a number with 10 digits, because it could be an account number'],
});

describe('the note', () => {
  it.each([
    ['', 0],
    ['   \n\t', 0],
    ['  two words \n', 9],
    // The service counts characters, and not the two halves that JavaScript sees.
    ['\u{1F600}\u{1F600}', 2],
    // The service removes these spaces too: one that does not break a line, and a separator.
    ['\u00a0\u2028\u001fa\u3000', 1],
    // It keeps these two, although JavaScript's trim() removes the second.
    ['\u0085a\ufeff', 3],
  ])('counts %j as %i, like the service', (text, expected) => {
    expect(noteLength(text)).toBe(expected);
  });

  it('is sent without the spaces around it', () => {
    expect(noteText(' \u00a0 by  phone \n')).toBe('by  phone');
  });

  it('may have 500 characters', () => {
    expect(MAX_NOTE).toBe(500);
    expect(noteLength(` ${'\u{1F600}'.repeat(500)} `)).toBe(MAX_NOTE);
  });
});

describe('resultOf', () => {
  it.each([0, 200, 302, 408, 413, 429, 500, 502, 503, 504])(
    'does not know the result after status %i',
    (status) => expect(resultOf(answer(status), false)).toEqual({ kind: 'unclear' }),
  );

  it.each([new LoginNotRenewed(), new Error('x'), undefined])(
    'does not know the result after another failure (%#)',
    (error) => expect(resultOf(error, false)).toEqual({ kind: 'unclear' }),
  );

  it('knows that the case was already decided, or does not exist', () => {
    for (const uncertain of [false, true]) {
      expect(resultOf(answer(409), uncertain)).toEqual({ kind: 'taken' });
      expect(resultOf(answer(404), uncertain)).toEqual({ kind: 'missing' });
    }
  });

  it('repeats what the service says about the note', () => {
    const expected = {
      kind: 'bad-note',
      message:
        'The note must not hold a number with 10 digits, because it could be an account number.',
    };
    expect(resultOf(badNote, false)).toEqual(expected);
    // The same note would have been refused the first time too, so nothing was saved.
    expect(resultOf(badNote, true)).toEqual(expected);
  });

  it.each([400, 401, 403])('knows that status %i saved nothing', (status) => {
    expect(resultOf(answer(status), false)).toEqual({ kind: 'refused' });
  });

  it.each([400, 401, 403])(
    'does not let status %i of a second try hide that the first may have been saved',
    (status) => expect(resultOf(answer(status), true)).toEqual({ kind: 'unclear' }),
  );
});

describe('savedAs', () => {
  const sent = { decision: 'APPROVE', note: 'Confirmed' } as const;
  const decided = { status: 'APPROVED', note: 'Confirmed', resolvedBy: 'me' } as CaseDetails;

  it('recognises the own decision', () => {
    expect(savedAs(decided, sent, 'me')).toBe(true);
    expect(savedAs({ ...decided, status: 'REJECTED' }, { ...sent, decision: 'REJECT' }, 'me')).toBe(
      true,
    );
  });

  it.each([
    [{ ...decided, status: 'REJECTED' }, 'me'],
    [{ ...decided, status: 'OPEN' }, 'me'],
    [{ ...decided, note: 'Other' }, 'me'],
    [{ ...decided, resolvedBy: 'you' }, 'me'],
    [{ ...decided, resolvedBy: null }, undefined],
  ] as [CaseDetails, string | undefined][])('and nothing else (%#)', (found, me) => {
    expect(savedAs(found, sent, me)).toBe(false);
  });
});
