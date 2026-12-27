import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import Keycloak from 'keycloak-js';
import { claimsFor, fakeToken } from '../../testing/fake-keycloak';
import { KEYCLOAK } from './keycloak';
import { LoginEnded, LoginNotRenewed, Session } from './session';

/** The real keycloak-js, because its own reaction to a failed refresh matters here. */
describe('Refreshing the token', () => {
  let session: Session;
  let keycloak: Keycloak;
  let login: ReturnType<typeof vi.spyOn>;
  const server = vi.fn<typeof fetch>();

  const tokens = (name: string, nonce?: string) => {
    const token = (kind: string) =>
      fakeToken({ ...claimsFor('customer'), jti: `${name}-${kind}`, nonce });
    return {
      access_token: token('access'),
      refresh_token: token('refresh'),
      id_token: token('id'),
    };
  };

  /** Seconds that the access token still has. */
  const tokenLasts = (seconds: number) => {
    if (keycloak.tokenParsed) keycloak.tokenParsed.exp = Math.floor(Date.now() / 1000) + seconds;
  };

  beforeEach(async () => {
    server.mockReset();
    vi.spyOn(globalThis, 'fetch').mockImplementation(server);
    const newPage = () => {
      TestBed.resetTestingModule();
      TestBed.configureTestingModule({ providers: [provideRouter([])] });
      session = TestBed.inject(Session);
      keycloak = TestBed.inject(KEYCLOAK);
    };
    newPage();
    await session.start();
    const sent = new URL(await keycloak.createLoginUrl()).searchParams;
    history.replaceState(null, '', `/#state=${sent.get('state')}&code=code`);
    server.mockResolvedValueOnce(Response.json(tokens('first', sent.get('nonce') ?? undefined)));
    newPage();
    await session.start();
    server.mockClear();
    login = vi.spyOn(keycloak, 'login').mockReturnValue(new Promise(() => undefined));
  });

  afterEach(() => {
    vi.restoreAllMocks();
    localStorage.clear();
    history.replaceState(null, '', '/');
  });

  it('does not refresh a token that lasts long enough', async () => {
    expect(await session.token()).toBe(keycloak.token);
    expect(server).not.toHaveBeenCalled();
  });

  it('refreshes an expired token before the call gets one', async () => {
    tokenLasts(-600);
    const next = tokens('second');
    server.mockResolvedValueOnce(Response.json(next));

    expect(await session.token()).toBe(next.access_token);
    expect(server).toHaveBeenCalledOnce();
  });

  describe.each<[string, () => Promise<Response>]>([
    ['there is no connection', () => Promise.reject(new TypeError('Failed to fetch'))],
    ...[429, 500, 502, 503, 504].map((status): [string, () => Promise<Response>] => [
      `the answer is ${status}`,
      async () => new Response('{}', { status }),
    ]),
    ['the answer is not a token', async () => new Response('<html>')],
  ])('when %s', (_reason, fail) => {
    it('uses the current token while it is valid', async () => {
      tokenLasts(20);
      const current = keycloak.token;
      server.mockImplementationOnce(fail);

      expect(await session.token()).toBe(current);
      expect(server).toHaveBeenCalledOnce();
      expect(login).not.toHaveBeenCalled();
    });

    it('fails the calls once it has expired, stays logged in, and works again later', async () => {
      tokenLasts(-1);
      server.mockImplementationOnce(fail);

      const calls = await Promise.allSettled([session.token(), session.token()]);
      for (const call of calls) {
        expect(call).toMatchObject({ status: 'rejected', reason: expect.any(LoginNotRenewed) });
      }
      expect(server).toHaveBeenCalledOnce();
      expect(session.role()).toBe('customer');
      expect(session.leaving()).toBe(false);
      expect(login).not.toHaveBeenCalled();

      const next = tokens('second');
      server.mockResolvedValueOnce(Response.json(next));
      expect(await session.token()).toBe(next.access_token);
    });
  });

  it('ends the login if Keycloak got a refresh whose answer was lost, because the token is used up', async () => {
    tokenLasts(20);
    const current = keycloak.token;
    server.mockRejectedValueOnce(new TypeError('Failed to fetch'));
    expect(await session.token()).toBe(current);
    expect(login).not.toHaveBeenCalled();

    server.mockResolvedValueOnce(Response.json({ error: 'invalid_grant' }, { status: 400 }));
    await expect(session.token()).rejects.toThrow(LoginEnded);
    expect(session.loggedIn()).toBe(false);
    expect(login).toHaveBeenCalledOnce();
  });

  it.each([20, -1])('ends the login when Keycloak refuses, %i seconds left', async (seconds) => {
    tokenLasts(seconds);
    server.mockResolvedValueOnce(Response.json({ error: 'invalid_grant' }, { status: 400 }));

    const calls = await Promise.allSettled([session.token(), session.token()]);

    for (const call of calls) {
      expect(call).toMatchObject({ status: 'rejected', reason: expect.any(LoginEnded) });
    }
    expect([keycloak.token, keycloak.refreshToken, keycloak.idToken]).toEqual([
      undefined,
      undefined,
      undefined,
    ]);
    expect(session.loggedIn()).toBe(false);
    expect(login).toHaveBeenCalledOnce();
  });
});
