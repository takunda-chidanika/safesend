import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Title } from '@angular/platform-browser';
import { provideRouter, Router } from '@angular/router';
import { of } from 'rxjs';
import { App } from './app';
import { routes } from './app.routes';
import { registerIcons } from './core/icons';
import { KEYCLOAK } from './core/keycloak';
import { Session } from './core/session';
import { FakeKeycloak } from '../testing/fake-keycloak';
import { LegalFiles } from './features/legal/legal-files';

describe('App', () => {
  let keycloak: FakeKeycloak;
  let fixture: ComponentFixture<App>;
  let page: HTMLElement;

  /** Opens an address the way a new page load does. */
  async function open(address: string, roles?: string[]) {
    keycloak = new FakeKeycloak();
    if (roles) keycloak.loggedInAs(...roles);
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        { provide: LegalFiles, useValue: { read: () => of([]) } },
        { provide: KEYCLOAK, useFactory: () => keycloak.asKeycloak() },
      ],
    });
    TestBed.runInInjectionContext(registerIcons);
    await TestBed.inject(Session).start();
    fixture = TestBed.createComponent(App);
    page = fixture.nativeElement;
    document.body.append(page);
    await goTo(address);
  }

  async function goTo(address: string) {
    await TestBed.inject(Router).navigateByUrl(address);
    await fixture.whenStable();
  }

  const heading = () => page.querySelector('main h1')?.textContent;
  const menu = () => page.querySelector('nav')?.textContent?.trim();
  const button = (name: string) =>
    [...page.querySelectorAll('button')].find((item) => item.textContent?.trim() === name);

  afterEach(() => page.remove());

  it.each<[string, string[] | undefined, string, string]>([
    ['/', undefined, 'Welcome to SafeSend', 'Start'],
    ['/terms', undefined, 'Terms of use', 'Start'],
    ['/', ['customer'], 'Payments', 'Payments'],
    ['/', ['analyst'], 'Cases', 'Cases'],
    ['/payments', ['customer'], 'Payments', 'Payments'],
    ['/payments', ['analyst'], 'Cases', 'Cases'],
    ['/cases', ['customer'], 'Payments', 'Payments'],
    ['/unknown', ['customer'], 'Payments', 'Payments'],
  ])('opens %s for the roles %j as "%s"', async (address, roles, expectedHeading, expectedMenu) => {
    await open(address, roles);

    expect(heading()).toBe(expectedHeading);
    expect(menu()).toBe(expectedMenu);
    expect(page.textContent).toContain('Demo, no real money');
    expect(page.querySelector('footer a[href="/terms"]')).not.toBeNull();
    expect(page.querySelector('footer a[href="/privacy"]')).not.toBeNull();
    expect(keycloak.login).not.toHaveBeenCalled();
  });

  it.each(['/payments', '/cases'])('leads from %s to the login', async (address) => {
    await open(address);

    expect(keycloak.login).toHaveBeenCalledOnce();
    expect(heading()).toBeUndefined();
    expect(page.querySelector('main [role=status]')?.textContent).toContain('login page');
  });

  it.each([[[]], [['customer', 'analyst']]])('shows no screen for the roles %j', async (roles) => {
    await open('/', roles);

    for (const address of ['/', '/payments', '/cases']) {
      await goTo(address);
      expect(heading()).toBe('No access');
      expect(menu()).toBe('Start');
    }
    expect(page.querySelector('[role=alert]')?.textContent).toContain(
      'either a customer or an analyst',
    );
    expect(button('Log out')).toBeDefined();
  });

  it('opens the login with the button', async () => {
    await open('/');
    button('Log in')?.click();
    await fixture.whenStable();

    expect(keycloak.login).toHaveBeenCalledOnce();
  });

  it('removes the page at once on logout', async () => {
    await open('/', ['customer']);
    button('Log out')?.click();
    await fixture.whenStable();

    expect(keycloak.logout).toHaveBeenCalledOnce();
    expect(heading()).toBeUndefined();
    expect(menu()).toBe('Start');
  });

  it('removes the page of the person when another tab logs out', async () => {
    await open('/', ['customer']);
    const old = page.querySelector('app-payments');
    expect(old?.isConnected).toBe(true);

    const otherTab = new BroadcastChannel('safesend-login');
    otherTab.postMessage('logout');
    await vi.waitFor(() => expect(heading()).toBe('Welcome to SafeSend'));
    otherTab.close();

    expect(old?.isConnected).toBe(false);
    expect(menu()).toBe('Start');
    expect(page.querySelector('[role=alert]')?.textContent).toContain('another tab');
    expect(keycloak.login).not.toHaveBeenCalled();
  });

  it('shows why the login did not work', async () => {
    await open('/', ['customer']);
    await TestBed.inject(Session).refused();
    await fixture.whenStable();

    expect(heading()).toBe('Welcome to SafeSend');
    expect(page.querySelector('[role=alert]')?.textContent).toContain('did not accept');
  });

  it('sets the title, and the focus on the heading after a change of page', async () => {
    await open('/', ['customer']);
    expect(TestBed.inject(Title).getTitle()).toBe('Payments - SafeSend');
    expect(document.activeElement).toBe(document.body);

    page.querySelector<HTMLAnchorElement>('footer a[href="/privacy"]')?.click();
    await vi.waitFor(() => expect(document.activeElement?.textContent).toBe('Privacy notice'));
    expect(TestBed.inject(Title).getTitle()).toBe('Privacy notice - SafeSend');
  });

  it('has a name for every control and marks the current page', async () => {
    await open('/', ['customer']);

    for (const control of page.querySelectorAll('a, button')) {
      expect(control.getAttribute('aria-label') ?? control.textContent?.trim()).toBeTruthy();
    }
    expect(page.querySelector('nav a')?.getAttribute('aria-current')).toBe('page');
  });
});
