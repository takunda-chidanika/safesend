import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from '../../app.routes';
import { KEYCLOAK } from '../../core/keycloak';
import { FakeKeycloak } from '../../../testing/fake-keycloak';

describe('LegalPage', () => {
  let server: HttpTestingController;
  let harness: RouterTestingHarness;
  const keycloak = new FakeKeycloak();
  const page = () => harness.routeNativeElement as HTMLElement;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: KEYCLOAK, useFactory: () => keycloak.asKeycloak() },
      ],
    });
    server = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  // Not whenStable: it would wait for the answer that the test has not given yet.
  const show = async (url: string) => {
    await harness.navigateByUrl(url);
    await vi.waitFor(() => expect(page().querySelector('[role=status]')).not.toBeNull());
  };

  it('shows the terms without a login, and HTML in the file only as text', async () => {
    await show('/terms');
    expect(page().querySelector('h1')?.textContent).toBe('Terms of use');

    server.expectOne('/legal/terms.md').flush('# Terms of use\n\n4. **Demo.** <img src=x> `MIT`.');
    await harness.fixture.whenStable();

    expect(page().querySelector('li')?.textContent).toBe('Demo. <img src=x> MIT.');
    expect(page().querySelector('ol')?.start).toBe(4);
    expect(page().querySelector('li strong')?.textContent).toBe('Demo.');
    expect(page().querySelector('img')).toBeNull();
    expect(page().querySelectorAll('h1')).toHaveLength(1);
    expect(keycloak.login).not.toHaveBeenCalled();
  });

  it('says what is wrong and tries again', async () => {
    await show('/privacy');
    server.expectOne('/legal/privacy.md').error(new ProgressEvent('error'));
    await harness.fixture.whenStable();
    expect(page().querySelector('[role=alert]')?.textContent).toContain('No connection');

    page().querySelector('button')?.click();
    await vi.waitFor(() => server.expectOne('/legal/privacy.md').flush('Hello'));
    await harness.fixture.whenStable();
    expect(page().querySelector('article')?.textContent).toContain('Hello');
    expect(page().querySelector('[role=alert]')).toBeNull();
  });
});
