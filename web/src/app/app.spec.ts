import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Title } from '@angular/platform-browser';
import { provideRouter, Router } from '@angular/router';
import { NEVER, of } from 'rxjs';
import { App } from './app';
import { routes } from './app.routes';
import { registerIcons } from './core/icons';
import { KEYCLOAK } from './core/keycloak';
import { Session } from './core/session';
import { FakeKeycloak } from '../testing/fake-keycloak';
import { CasesApi } from './features/cases/cases-api';
import { ComparisonApi, ComparisonResult } from './features/comparison/comparison-api';
import { LegalFiles } from './features/legal/legal-files';
import { ProblemsApi } from './features/problems/problems-api';

const NO_PAYMENTS: ComparisonResult = {
  mode: 'SHADOW',
  total: 0,
  compared: 0,
  agreed: 0,
  notCompared: { onlyOldRule: 0, newRulesFailed: 0 },
  pairs: [],
  disagreements: [],
  hasMore: false,
};
const EVENT = {
  id: '44444444-3333-4333-8333-333333333333',
  service: 'WALLET',
  position: 'transfer.scored/3/17',
  reason: 'UNREADABLE_EVENT',
  setAsideAt: '2026-12-27T08:00:00Z',
  status: 'OPEN',
};
const CASE = '/cases/33333333-3333-4333-8333-333333333333';

describe('App', () => {
  let keycloak: FakeKeycloak;
  let fixture: ComponentFixture<App>;
  let page: HTMLElement;
  let openCount = 0;
  const problems = vi.fn(() => of({ events: [EVENT], openCount, hasMore: false }));

  /** Opens an address the way a new page load does. */
  async function open(address: string, roles?: string[]) {
    keycloak = new FakeKeycloak();
    if (roles) keycloak.loggedInAs(...roles);
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        {
          provide: CasesApi,
          useValue: { open: () => of({ cases: [], hasMore: false }), read: () => NEVER },
        },
        { provide: ComparisonApi, useValue: { read: () => of(NO_PAYMENTS) } },
        { provide: ProblemsApi, useValue: { list: problems } },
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
  const menu = () =>
    [...page.querySelectorAll('nav a')].map((link) => link.textContent?.trim()).join(', ');
  const button = (name: string) =>
    [...page.querySelectorAll('button')].find((item) => item.textContent?.trim() === name);

  beforeEach(() => {
    openCount = 0;
    problems.mockClear();
  });

  afterEach(() => page.remove());

  it.each<[string, string[] | undefined, string, string]>([
    ['/', undefined, 'Welcome to SafeSend', 'Start'],
    ['/terms', undefined, 'Terms of use', 'Start'],
    ['/', ['customer'], 'Payments', 'Payments'],
    ['/', ['analyst'], 'Cases', 'Cases, Comparison, Problems'],
    ['/payments', ['customer'], 'Payments', 'Payments'],
    ['/payments', ['analyst'], 'Cases', 'Cases, Comparison, Problems'],
    ['/cases', ['customer'], 'Payments', 'Payments'],
    ['/problems', ['analyst'], 'Problems', 'Cases, Comparison, Problems'],
    ['/problems', ['customer'], 'Payments', 'Payments'],
    [CASE, ['customer'], 'Payments', 'Payments'],
    ['/comparison', ['analyst'], 'Comparison', 'Cases, Comparison, Problems'],
    ['/comparison', ['customer'], 'Payments', 'Payments'],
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

  it.each(['/payments', '/cases', CASE, '/comparison', '/problems'])('leads from %s to the login', async (address) => {
    await open(address);

    expect(keycloak.login).toHaveBeenCalledOnce();
    expect(heading()).toBeUndefined();
    expect(page.querySelector('main [role=status]')?.textContent).toContain('login page');
  });

  it.each([[[]], [['customer', 'analyst']]])('shows no screen for the roles %j', async (roles) => {
    await open('/', roles);

    for (const address of ['/', '/payments', '/cases', '/comparison', '/problems']) {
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

  it('leaves a case page for the start page when the login page cannot be opened', async () => {
    await open(CASE, ['analyst']);
    expect(heading()).toBe('Case');
    // app.html removes the page before the router leaves it.
    let fail = (_error: Error): void => undefined;
    keycloak.login.mockReturnValue(new Promise<void>((_, reject) => (fail = reject)));
    await TestBed.inject(Session).login();
    await vi.waitFor(() => expect(page.querySelector('app-case-page')).toBeNull());
    fail(new Error('offline'));

    await vi.waitFor(() => expect(heading()).toBe('Welcome to SafeSend'));
    expect(TestBed.inject(Router).url).toBe('/');
    expect(page.querySelector('[role=alert]')?.textContent).toContain('did not work');
  });

  it('sets the title, and the focus on the heading after a change of page', async () => {
    await open('/', ['customer']);
    expect(TestBed.inject(Title).getTitle()).toBe('Payments - SafeSend');
    expect(document.activeElement).toBe(document.body);

    page.querySelector<HTMLAnchorElement>('footer a[href="/privacy"]')?.click();
    await vi.waitFor(() => expect(document.activeElement?.textContent).toBe('Privacy notice'));
    expect(TestBed.inject(Title).getTitle()).toBe('Privacy notice - SafeSend');
  });

  it('has one entry of the menu marked, and a title, for the comparison', async () => {
    await open('/', ['analyst']);
    page.querySelector<HTMLAnchorElement>('nav a[href="/comparison"]')?.click();

    await vi.waitFor(() => expect(document.activeElement?.textContent).toBe('Comparison'));
    expect(TestBed.inject(Title).getTitle()).toBe('Comparison - SafeSend');
    const current = page.querySelectorAll('nav a[aria-current=page]');
    expect([...current].map((link) => link.textContent?.trim())).toEqual(['Comparison']);
  });

  it('has a name for every control and marks the current page', async () => {
    await open('/', ['customer']);

    for (const control of page.querySelectorAll('a, button')) {
      expect(control.getAttribute('aria-label') ?? control.textContent?.trim()).toBeTruthy();
    }
    expect(page.querySelector('nav a')?.getAttribute('aria-current')).toBe('page');
  });

  const entry = () => page.querySelector('nav a[href="/problems"]');

  it('shows how many problems are open in the menu, with a name that says so', async () => {
    openCount = 3;
    await open('/', ['analyst']);

    expect(entry()?.getAttribute('aria-label')).toBe('Problems, 3 open');
    expect(entry()?.querySelector('.count')?.textContent).toBe('3');
  });

  it('shows no number when no problem is open', async () => {
    await open('/', ['analyst']);

    expect(entry()?.getAttribute('aria-label')).toBeNull();
    expect(entry()?.querySelector('.count')).toBeNull();
  });

  it.each([[['customer']], [undefined]])('asks for no problems for the roles %j', async (roles) => {
    await open('/', roles);
    await goTo('/problems');

    expect(problems).not.toHaveBeenCalled();
  });
});
