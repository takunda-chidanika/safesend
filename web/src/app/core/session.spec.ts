import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { KEYCLOAK } from './keycloak';
import { Session } from './session';
import { claimsFor, FakeKeycloak } from '../../testing/fake-keycloak';

describe('Session', () => {
  let keycloak: FakeKeycloak;
  let session: Session;

  beforeEach(() => {
    vi.useFakeTimers();
    keycloak = new FakeKeycloak();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        { provide: KEYCLOAK, useFactory: () => keycloak.asKeycloak() },
      ],
    });
    session = TestBed.inject(Session);
  });

  afterEach(() => vi.useRealTimers());

  it('uses PKCE with S256, no iframe, and keeps the ID token out of addresses', async () => {
    await session.start();

    expect(keycloak.init).toHaveBeenCalledExactlyOnceWith({
      flow: 'standard',
      pkceMethod: 'S256',
      checkLoginIframe: false,
      responseMode: 'fragment',
      logoutMethod: 'POST',
      redirectUri: `${location.origin}/`,
    });
  });

  it('does not send anyone to the login by itself when the app starts', async () => {
    await session.start();

    expect(session.loggedIn()).toBe(false);
    expect(keycloak.login).not.toHaveBeenCalled();
  });

  it.each([
    [['customer'], 'customer'],
    [['analyst'], 'analyst'],
    [['customer', 'other'], 'customer'],
    [['customer', 'analyst'], undefined],
    [[], undefined],
  ])('reads the roles %j as %s', async (roles, expected) => {
    keycloak.loggedInAs(...roles);
    await session.start();

    expect(session.loggedIn()).toBe(true);
    expect(session.role()).toBe(expected);
  });

  it('has no role when the token names none at all', async () => {
    keycloak.loggedInAs();
    delete keycloak.tokenParsed?.realm_access;
    await session.start();

    expect(session.role()).toBeUndefined();
  });

  it('says so when the login failed, and keeps nothing', async () => {
    keycloak.loggedInAs('customer').init.mockRejectedValue({ error: 'access_denied' });
    await session.start();

    expect(session.loggedIn()).toBe(false);
    expect(session.problem()).toContain('did not work');
    expect(keycloak.token).toBeUndefined();
    expect(keycloak.login).not.toHaveBeenCalled();
  });

  it('refreshes the token shortly before it expires, without any call', async () => {
    keycloak.loggedInAs('customer');
    await session.start();
    keycloak.updateToken.mockImplementation(async () => {
      keycloak.tokenParsed = claimsFor('customer');
      return true;
    });

    await vi.advanceTimersByTimeAsync(279_000);
    expect(keycloak.updateToken).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(2_000);
    expect(keycloak.updateToken).toHaveBeenCalledExactlyOnceWith(30);

    // And the new one again.
    await vi.advanceTimersByTimeAsync(281_000);
    expect(keycloak.updateToken).toHaveBeenCalledTimes(2);
  });

  it('allows for a clock that differs from the server', async () => {
    keycloak.loggedInAs('customer');
    // This computer is 100 seconds behind, so the token seems to last longer than it does.
    keycloak.timeSkew = -100;
    await session.start();

    await vi.advanceTimersByTimeAsync(181_000);
    expect(keycloak.updateToken).toHaveBeenCalledOnce();
  });

  it('goes to the login and keeps nothing when the refresh fails', async () => {
    keycloak.loggedInAs('customer');
    await session.start();
    keycloak.updateToken.mockRejectedValue(new Error('refused'));

    await expect(session.token()).rejects.toThrow('login has ended');

    expect(keycloak.token).toBeUndefined();
    expect(session.loggedIn()).toBe(false);
    expect(session.role()).toBeUndefined();
    expect(keycloak.login).toHaveBeenCalledOnce();
  });

  it('goes to the login only once when several calls fail together', async () => {
    keycloak.loggedInAs('customer');
    await session.start();
    keycloak.updateToken.mockRejectedValue(new Error('refused'));

    await Promise.allSettled([session.token(), session.token(), session.refused()]);
    await vi.advanceTimersByTimeAsync(600_000);

    expect(keycloak.login).toHaveBeenCalledOnce();
  });

  it('gives out no token when nobody is logged in', async () => {
    await session.start();

    await expect(session.token()).rejects.toThrow('login has ended');
    expect(keycloak.updateToken).not.toHaveBeenCalled();
    expect(keycloak.login).toHaveBeenCalledOnce();
  });

  it('ends the Keycloak session on logout and forgets the person', async () => {
    keycloak.loggedInAs('customer');
    await session.start();
    let idTokenAtLogout: string | undefined;
    keycloak.logout.mockImplementation(async () => {
      idTokenAtLogout = keycloak.idToken;
    });

    await session.logout();

    expect(keycloak.logout).toHaveBeenCalledExactlyOnceWith({
      redirectUri: `${location.origin}/`,
    });
    expect(idTokenAtLogout).toBe('id-1');
    expect(keycloak.token).toBeUndefined();
    expect(session.loggedIn()).toBe(false);
    await vi.advanceTimersByTimeAsync(600_000);
    expect(keycloak.updateToken).not.toHaveBeenCalled();
  });

  it('drops a token that arrives after the logout', async () => {
    keycloak.loggedInAs('customer');
    await session.start();
    let finishRefresh = () => {};
    keycloak.updateToken.mockImplementation(
      () =>
        new Promise((resolve) => {
          finishRefresh = () => {
            keycloak.loggedInAs('customer');
            resolve(true);
          };
        }),
    );

    const call = expect(session.token()).rejects.toThrow('login has ended');
    await session.logout();
    finishRefresh();
    await call;

    expect(keycloak.token).toBeUndefined();
    expect(session.loggedIn()).toBe(false);
  });

  describe('when the API refuses the token', () => {
    it('asks for the password again', async () => {
      keycloak.loggedInAs('customer');
      if (keycloak.tokenParsed?.iat) keycloak.tokenParsed.auth_time = keycloak.tokenParsed.iat - 61;
      await session.start();

      void session.refused();
      await vi.advanceTimersByTimeAsync(0);

      // Without the password Keycloak would send the person straight back, and that could go on forever.
      expect(keycloak.login).toHaveBeenCalledExactlyOnceWith({
        redirectUri: `${location.origin}/`,
        prompt: 'login',
      });
      expect(keycloak.token).toBeUndefined();
    });

    it('stops with a message when the password was typed just now', async () => {
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl');
      keycloak.loggedInAs('customer');
      await session.start();

      await session.refused();

      expect(keycloak.login).not.toHaveBeenCalled();
      expect(keycloak.token).toBeUndefined();
      expect(session.loggedIn()).toBe(false);
      expect(session.problem()).toContain('did not accept');
      expect(navigate).toHaveBeenCalledWith('/');
    });
  });

  it('shows a message when the login page cannot be opened', async () => {
    await session.start();
    keycloak.login.mockRejectedValue(new Error('no crypto'));

    await session.login();

    expect(session.leaving()).toBe(false);
    expect(session.problem()).toContain('did not work');
  });
});
