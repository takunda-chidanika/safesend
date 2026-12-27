import { createEnvironmentInjector, EnvironmentInjector } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { FakeKeycloak } from '../../testing/fake-keycloak';
import { KEYCLOAK } from './keycloak';
import { Session } from './session';

/** Every Session has its own Keycloak and router, like a tab. Only the real BroadcastChannel joins them. */
describe('Session in several tabs', () => {
  const tabs: EnvironmentInjector[] = [];
  const messages: unknown[] = [];
  let listener: BroadcastChannel;

  function openTab(passwordTypedAt?: number, name = 'one') {
    const keycloak = new FakeKeycloak();
    const logIn = () => {
      keycloak.loggedInAs('customer');
      keycloak.token = `access-${name}`;
      if (keycloak.tokenParsed) {
        keycloak.tokenParsed.sub = `person-${name}`;
        keycloak.tokenParsed.auth_time = passwordTypedAt;
      }
    };
    if (passwordTypedAt) logIn();
    const router = { navigateByUrl: vi.fn(async () => true) };
    const injector = createEnvironmentInjector(
      [
        { provide: Session, useClass: Session },
        { provide: KEYCLOAK, useValue: keycloak },
        { provide: Router, useValue: router },
      ],
      TestBed.inject(EnvironmentInjector),
    );
    tabs.push(injector);
    return { keycloak, router, logIn, session: injector.get(Session) };
  }
  type Tab = ReturnType<typeof openTab>;

  /** Long enough for a message to arrive, or to be sure that it did nothing. */
  const settle = () => new Promise((resolve) => setTimeout(resolve, 50));

  function expectEnded({ keycloak, router, session }: Tab) {
    expect(session.loggedIn()).toBe(false);
    expect(session.leaving()).toBe(false);
    expect([keycloak.token, keycloak.idToken, keycloak.tokenParsed]).toEqual([
      undefined,
      undefined,
      undefined,
    ]);
    expect(session.problem()).toContain('another tab');
    expect(router.navigateByUrl).toHaveBeenCalledExactlyOnceWith('/');
    expect(keycloak.login).not.toHaveBeenCalled();
  }

  function expectUntouched({ keycloak, router, session }: Tab) {
    expect(session.loggedIn()).toBe(true);
    expect(keycloak.token).toBeDefined();
    expect(router.navigateByUrl).not.toHaveBeenCalled();
  }

  beforeEach(() => {
    messages.length = 0;
    listener = new BroadcastChannel('safesend-login');
    listener.onmessage = ({ data }) => messages.push(data);
  });

  afterEach(() => {
    listener.close();
    for (const tab of tabs.splice(0)) tab.destroy();
  });

  it('ends the login in every tab on logout, without starting a new one', async () => {
    const first = openTab(1000);
    const second = openTab(1000);
    await first.session.start();
    await second.session.start();

    await first.session.logout();
    await settle();

    expectEnded(second);
    await expect(second.session.token()).rejects.toThrow('login has ended');
    expect(second.keycloak.login).not.toHaveBeenCalled();
    expect(first.router.navigateByUrl).not.toHaveBeenCalled();
    // The time of the password, and nothing about the person.
    expect(messages).toEqual([1000, 1000, 'logout']);
  });

  it('drops the token of a refresh that was under way', async () => {
    const first = openTab(1000);
    const second = openTab(1000);
    await first.session.start();
    await second.session.start();
    let finishRefresh = () => {};
    second.keycloak.updateToken.mockImplementation(
      () =>
        new Promise((resolve) => {
          finishRefresh = () => {
            second.logIn();
            resolve(true);
          };
        }),
    );
    const call = expect(second.session.token()).rejects.toThrow('login has ended');

    await first.session.logout();
    await settle();
    finishRefresh();
    await call;

    expectEnded(second);
  });

  it('starts no login when Keycloak refuses a refresh after the logout', async () => {
    const first = openTab(1000);
    const second = openTab(1000);
    await first.session.start();
    await second.session.start();
    let refuse = () => {};
    second.keycloak.updateToken.mockImplementation(
      () => new Promise((_, reject) => (refuse = () => reject({ response: { status: 400 } }))),
    );
    const call = expect(second.session.token()).rejects.toThrow('login has ended');

    await first.session.logout();
    await settle();
    refuse();
    await call;

    expectEnded(second);
  });

  it('ends the login of a tab that was still loading', async () => {
    const first = openTab(1000);
    await first.session.start();
    const second = openTab();
    let finishLoading = () => {};
    second.keycloak.init.mockImplementation(
      () =>
        new Promise((resolve) => {
          finishLoading = () => {
            second.logIn();
            if (second.keycloak.tokenParsed) second.keycloak.tokenParsed.auth_time = 1000;
            resolve(true);
          };
        }),
    );
    const loading = second.session.start();

    await first.session.logout();
    await settle();
    finishLoading();
    await loading;
    await settle();

    expectEnded(second);
  });

  it('does not go on as the first person when another one logs in', async () => {
    const first = openTab(1000, 'one');
    await first.session.start();
    const second = openTab(2000, 'two');
    await second.session.start();
    await settle();

    expectEnded(first);
    expectUntouched(second);
  });

  it('lets the newer login win when the older tab finishes loading last', async () => {
    const second = openTab(2000, 'two');
    const first = openTab(1000, 'one');
    let finishLoading = () => {};
    first.keycloak.init.mockImplementation(
      () => new Promise((resolve) => (finishLoading = () => resolve(true))),
    );
    const loading = first.session.start();
    await second.session.start();
    await settle();
    finishLoading();
    await loading;
    await settle();

    expectEnded(first);
    expectUntouched(second);
  });

  it('leaves a tab alone when the same login is opened once more', async () => {
    const first = openTab(1000);
    const second = openTab(1000);
    await first.session.start();
    await second.session.start();
    await settle();

    expectUntouched(first);
    expectUntouched(second);
  });

  it('ends the login when the time of the password is unknown', async () => {
    const first = openTab(1000);
    await first.session.start();
    if (first.keycloak.tokenParsed) delete first.keycloak.tokenParsed.auth_time;
    await openTab(1000).session.start();
    await settle();

    expectEnded(first);
  });

  it('does not disturb a tab where nobody is logged in', async () => {
    const first = openTab(1000);
    const second = openTab();
    await first.session.start();
    await second.session.start();

    await first.session.logout();
    await settle();

    expect(second.router.navigateByUrl).not.toHaveBeenCalled();
    expect(second.session.problem()).toBeUndefined();
    expect(messages).toEqual([1000, 'logout']);
  });
});
