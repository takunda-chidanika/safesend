import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Observable, of, Subject, throwError } from 'rxjs';
import { KEYCLOAK } from '../../core/keycloak';
import { Session } from '../../core/session';
import { FakeKeycloak } from '../../../testing/fake-keycloak';
import { OpenProblems } from './open-problems';
import { ProblemsApi, SetAsideEvents } from './problems-api';

const MINUTE = 60_000;
const answer = (openCount: number) => of({ events: [], openCount, hasMore: false });

describe('OpenProblems', () => {
  const list = vi.fn<() => Observable<SetAsideEvents>>();
  let problems: OpenProblems;

  async function loggedInAs(...roles: string[]) {
    TestBed.configureTestingModule({
      providers: [
        { provide: ProblemsApi, useValue: { list } },
        {
          provide: KEYCLOAK,
          useFactory: () => new FakeKeycloak().loggedInAs(...roles).asKeycloak(),
        },
      ],
    });
    await TestBed.inject(Session).start();
    problems = TestBed.inject(OpenProblems);
    problems.watch();
    TestBed.tick();
  }

  const wait = (time: number) => vi.advanceTimersByTimeAsync(time);
  const input = () => document.dispatchEvent(new Event('keydown'));

  beforeEach(() => {
    vi.useFakeTimers();
    list.mockReset().mockReturnValue(answer(2));
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  it('asks at once, and then once a minute', async () => {
    await loggedInAs('analyst');
    expect([list.mock.calls.length, problems.count()]).toEqual([1, 2]);

    list.mockReturnValue(answer(3));
    await wait(MINUTE - 1);
    expect(list).toHaveBeenCalledTimes(1);
    await wait(1);
    expect([list.mock.calls.length, problems.count()]).toEqual([2, 3]);
  });

  // The real call reads the login, which changes with every refresh of the token.
  it('does not start again when something that the call reads changes', async () => {
    const token = signal(1);
    list.mockImplementation(() => {
      token();
      return answer(2);
    });
    await loggedInAs('analyst');
    token.set(2);
    TestBed.tick();

    expect(list).toHaveBeenCalledTimes(1);
  });

  it.each([[['customer']], [['customer', 'analyst']], [[]]])(
    'never asks for the roles %j',
    async (roles) => {
      await loggedInAs(...roles);
      await wait(5 * MINUTE);
      expect(list).not.toHaveBeenCalled();
    },
  );

  it('stops and forgets the number after logout', async () => {
    await loggedInAs('analyst');
    await TestBed.inject(Session).logout();
    TestBed.tick();
    await wait(5 * MINUTE);

    expect([list.mock.calls.length, problems.count()]).toEqual([1, 0]);
  });

  it('drops an answer that comes after logout', async () => {
    const late = new Subject<SetAsideEvents>();
    list.mockReturnValue(late);
    await loggedInAs('analyst');
    await TestBed.inject(Session).logout();
    TestBed.tick();
    late.next({ events: [], openCount: 9, hasMore: false });

    expect(problems.count()).toBe(0);
  });

  it('keeps the last number when a refresh fails', async () => {
    await loggedInAs('analyst');
    list.mockReturnValue(throwError(() => new Error('offline')));
    await wait(MINUTE);
    expect(problems.count()).toBe(2);

    list.mockReturnValue(answer(1));
    await wait(MINUTE);
    expect(problems.count()).toBe(1);
  });

  // Every call can refresh the token, so these calls must not keep an unattended login alive.
  it('pauses without input for 10 minutes, and goes on after input', async () => {
    await loggedInAs('analyst');
    await wait(30 * MINUTE);
    expect(list).toHaveBeenCalledTimes(11);

    input();
    await wait(MINUTE);
    expect(list).toHaveBeenCalledTimes(12);
  });

  it('does not ask while the tab is hidden', async () => {
    await loggedInAs('analyst');
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true);
    await wait(3 * MINUTE);
    expect(list).toHaveBeenCalledTimes(1);

    hidden.mockReturnValue(false);
    await wait(MINUTE);
    expect(list).toHaveBeenCalledTimes(2);
  });
});
