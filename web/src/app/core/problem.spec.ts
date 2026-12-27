import { HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { readableProblem } from './problem';
import { LoginEnded, LoginNotRenewed } from './session';

const answer = (status: number, error: unknown = null, headers = {}) =>
  new HttpErrorResponse({ status, error, headers: new HttpHeaders(headers) });

describe('readableProblem', () => {
  it('uses the explanation of the API', () => {
    const error = { title: 'Not Found', status: 404, detail: 'Account not found' };
    expect(readableProblem(answer(404, error))).toBe('Account not found.');
  });

  it('adds the list of mistakes', () => {
    const error = { detail: 'The request is not valid', errors: ['amount must be positive', 7] };
    expect(readableProblem(answer(400, error))).toBe(
      'The request is not valid: amount must be positive.',
    );
  });

  it.each([
    [0, 'No connection'],
    [401, 'Log in again'],
    [429, 'Wait a moment'],
    [500, 'may already have gone through'],
    [502, 'may already have gone through'],
    [503, 'Wait a moment'],
    [504, 'may already have gone through'],
  ])('says what to do after status %i', (status, expected) => {
    // The services talk to programs here, for example about the Idempotency-Key.
    const message = readableProblem(answer(status, { detail: 'Use the Idempotency-Key.' }));
    expect(message).toContain(expected);
    expect(message).not.toContain('Idempotency-Key');
  });

  it('names the waiting time if the server gives one', () => {
    expect(readableProblem(answer(429, null, { 'Retry-After': '5' }))).toContain('Wait 5 seconds');
    const date = { 'Retry-After': 'Wed, 21 Oct 2026 07:28:00 GMT' };
    expect(readableProblem(answer(429, null, date))).toContain('Wait a moment');
  });

  it.each([answer(404, '<html>'), answer(418), answer(400, { detail: 7 }), new Error('x'), null])(
    'has a message for anything else (%#)',
    (error) => {
      expect(readableProblem(error)).toBe('Something went wrong. Try again in a moment.');
    },
  );

  it('says to try again when the login could not be renewed', () => {
    expect(readableProblem(new LoginNotRenewed())).toBe(
      'The login could not be renewed. Try again in a moment.',
    );
  });

  it('explains an ended login', () => {
    expect(readableProblem(new LoginEnded())).toBe('Your login has ended. Log in again.');
  });
});
