import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import Keycloak from 'keycloak-js';
import { KEYCLOAK } from './keycloak';
import { Session } from './session';
import { claimsFor, fakeToken } from '../../testing/fake-keycloak';

/** The real keycloak-js with a whole login. Only Keycloak's answers and the change of page are replaced. */
describe('Tokens and browser storage', () => {
  const written: string[] = [];
  const answers: Response[] = [];
  let refreshes: URLSearchParams[];

  function answer(name: string, nonce?: string): string[] {
    const claims = claimsFor('customer');
    const tokens = {
      access_token: fakeToken({ ...claims, jti: `${name}-access` }),
      refresh_token: fakeToken({ ...claims, jti: `${name}-refresh` }),
      id_token: fakeToken({ ...claims, jti: `${name}-id`, nonce }),
    };
    answers.push(Response.json(tokens));
    return Object.values(tokens);
  }

  function newPage(): { session: Session; keycloak: Keycloak } {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    return { session: TestBed.inject(Session), keycloak: TestBed.inject(KEYCLOAK) };
  }

  beforeEach(() => {
    localStorage.clear();
    sessionStorage.clear();
    written.length = answers.length = 0;
    refreshes = [];
    const setItem = Storage.prototype.setItem;
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(function (
      this: Storage,
      key: string,
      value: string,
    ) {
      written.push(key, value);
      setItem.call(this, key, value);
    });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) => {
      const body = init?.body as URLSearchParams;
      if (body.get('grant_type') === 'refresh_token') refreshes.push(body);
      const next = answers.shift();
      if (!next) throw new Error('No answer was prepared');
      return next;
    });
  });

  afterEach(() => {
    vi.restoreAllMocks();
    history.replaceState(null, '', '/');
  });

  it('writes no token to any storage during login, refresh and logout', async () => {
    // Leaving the app for the login page.
    const before = newPage();
    await before.session.start();
    const address = new URL(await before.keycloak.createLoginUrl());
    expect(address.pathname).toBe('/auth/realms/safesend/protocol/openid-connect/auth');
    expect(address.searchParams.get('redirect_uri')).toBe(`${location.origin}/`);
    expect(address.searchParams.get('code_challenge_method')).toBe('S256');
    expect(localStorage.length).toBe(1);

    // Coming back with a code.
    const state = address.searchParams.get('state');
    history.replaceState(null, '', `/#state=${state}&code=one-time-code`);
    const tokens = answer('first', address.searchParams.get('nonce') ?? undefined);
    const { session, keycloak } = newPage();
    await session.start();
    expect(session.role()).toBe('customer');
    expect(await session.token()).toBe(tokens[0]);
    expect(location.href).toBe(`${location.origin}/`);
    expect(localStorage.length).toBe(0);

    // Three calls at the same moment: one refresh, because a refresh token works once.
    if (keycloak.tokenParsed) keycloak.tokenParsed.exp = 0;
    tokens.push(...answer('second'));
    const received = await Promise.all([session.token(), session.token(), session.token()]);
    expect(new Set(received)).toEqual(new Set([tokens[3]]));
    expect(refreshes.map((body) => body.get('refresh_token'))).toEqual([tokens[1]]);

    vi.spyOn(HTMLFormElement.prototype, 'submit').mockImplementation(() => undefined);
    await session.logout();
    expect([keycloak.token, keycloak.refreshToken, keycloak.idToken]).toEqual([
      undefined,
      undefined,
      undefined,
    ]);

    expect(written.length).toBeGreaterThan(0);
    const everything = [...written, document.cookie, location.href].join('\n');
    for (const token of tokens) expect(everything).not.toContain(token);
    expect(localStorage.length + sessionStorage.length).toBe(0);
  });

  it('refuses an answer that belongs to another login', async () => {
    const before = newPage();
    await before.session.start();
    const address = new URL(await before.keycloak.createLoginUrl());
    history.replaceState(null, '', `/#state=${address.searchParams.get('state')}&code=code`);
    answer('stolen', 'another-nonce');

    const { session, keycloak } = newPage();
    await session.start();

    expect(session.loggedIn()).toBe(false);
    expect(keycloak.token).toBeUndefined();
  });
});
