import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ApplicationInitStatus } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { App } from './app';
import { appConfig } from './app.config';
import { KEYCLOAK } from './core/keycloak';
import { FakeKeycloak } from '../testing/fake-keycloak';

const ID = '33333333-3333-4333-8333-333333333333';
const LIST = '/api/set-aside-events';

/** The refresh of the number in the menu is a call that nobody asked for. */
describe('The number in the menu and the login', () => {
  let keycloak: FakeKeycloak;
  let server: HttpTestingController;
  let fixture: ComponentFixture<App>;
  let page: HTMLElement;

  const note = () => page.querySelector('textarea') as HTMLTextAreaElement;
  const badge = () => page.querySelector('nav .count')?.textContent;
  const button = (name: string) =>
    [...document.querySelectorAll('button')].find((item) => item.textContent?.trim() === name);
  const call = (url: string) => vi.waitFor(() => server.expectOne(url));
  const aMinute = () => vi.advanceTimersByTimeAsync(60_000);

  /** Every test starts on a case, with a note that is not saved. */
  beforeEach(async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
    keycloak = new FakeKeycloak().loggedInAs('analyst');
    TestBed.configureTestingModule({
      providers: [
        ...appConfig.providers,
        provideHttpClientTesting(),
        { provide: KEYCLOAK, useFactory: () => keycloak.asKeycloak() },
      ],
    });
    await TestBed.inject(ApplicationInitStatus).donePromise;
    server = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(App);
    page = fixture.nativeElement;
    document.body.append(page);
    void TestBed.inject(Router).navigateByUrl(`/cases/${ID}`);

    (await call(LIST)).flush({ events: [], openCount: 2, hasMore: false });
    (await call(`/api/cases/${ID}`)).flush({ status: 'OPEN', reasons: [], amount: '1.00' });
    await vi.waitFor(() => expect(note()).not.toBeNull());
    note().value = 'By phone';
    note().dispatchEvent(new Event('input'));
    await fixture.whenStable();
  });

  afterEach(() => {
    page.remove();
    vi.useRealTimers();
  });

  const nothingChanged = async () => {
    await fixture.whenStable();
    expect(keycloak.login).not.toHaveBeenCalled();
    expect(note().value).toBe('By phone');
    expect(badge()).toBe('2');
  };

  /** Keycloak would refuse to refresh it. */
  const loginIsOver = () => {
    keycloak.isTokenExpired.mockReturnValue(true);
    keycloak.updateToken.mockRejectedValue({ response: { status: 400 } });
  };

  it('gives up quietly when the token has expired', async () => {
    loginIsOver();
    keycloak.updateToken.mockClear();
    await aMinute();

    await nothingChanged();
    expect(keycloak.updateToken).not.toHaveBeenCalled();
    server.expectNone(LIST);
  });

  it('ignores a refused token', async () => {
    await aMinute();
    (await call(LIST)).flush(null, { status: 401, statusText: 'Unauthorized' });

    await nothingChanged();
  });

  it('asks again once something else has refreshed the token', async () => {
    keycloak.isTokenExpired.mockReturnValue(true);
    await aMinute();
    server.expectNone(LIST);

    keycloak.isTokenExpired.mockReturnValue(false);
    await aMinute();
    (await call(LIST)).flush({ events: [], openCount: 3, hasMore: false });
    await fixture.whenStable();
    expect(badge()).toBe('3');
  });

  it('still leads to the login when the person sends the decision', async () => {
    loginIsOver();
    await aMinute();
    button('Approve...')?.click();
    await vi.waitFor(() => expect(button('Approve payment')).toBeDefined());
    button('Approve payment')?.click();

    await vi.waitFor(() => expect(keycloak.login).toHaveBeenCalledOnce());
  });
});
