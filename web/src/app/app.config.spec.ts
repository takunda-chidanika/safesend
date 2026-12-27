import { Location } from '@angular/common';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ApplicationInitStatus } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from './app.config';
import { KEYCLOAK } from './core/keycloak';
import { FakeKeycloak } from '../testing/fake-keycloak';

const FIRST = '/cases/11111111-3333-4333-8333-333333333333';
const SECOND = '/cases/22222222-3333-4333-8333-333333333333';

describe('appConfig', () => {
  it('goes back to the list after "Stay", and not to an older case', async () => {
    TestBed.configureTestingModule({
      providers: [
        ...appConfig.providers,
        provideHttpClientTesting(),
        {
          provide: KEYCLOAK,
          useFactory: () => new FakeKeycloak().loggedInAs('analyst').asKeycloak(),
        },
      ],
    });
    await TestBed.inject(ApplicationInitStatus).donePromise;
    const server = TestBed.inject(HttpTestingController);
    const router = TestBed.inject(Router);
    const location = TestBed.inject(Location);
    const harness = await RouterTestingHarness.create();
    router.initialNavigation();

    const read = async (url: string) => {
      await harness.navigateByUrl(url);
      await vi.waitFor(() =>
        server.expectOne(`/api${url}`).flush({ status: 'OPEN', reasons: [], amount: '1.00' }),
      );
      await vi.waitFor(() =>
        expect(harness.fixture.nativeElement.querySelector('textarea')).not.toBeNull(),
      );
    };
    const backAnd = async (answer: string) => {
      location.back();
      const find = () =>
        [...document.querySelectorAll('mat-dialog-container button')].find(
          (item) => item.textContent?.trim() === answer,
        ) as HTMLButtonElement | undefined;
      await vi.waitFor(() => expect(find()).toBeDefined());
      find()!.click();
      await vi.waitFor(() => expect(router.getCurrentNavigation()).toBeNull());
      await vi.waitFor(() => expect(find()).toBeUndefined());
    };

    await harness.navigateByUrl('/cases');
    await read(FIRST);
    await harness.navigateByUrl('/cases');
    await read(SECOND);
    const note = harness.fixture.nativeElement.querySelector('textarea') as HTMLTextAreaElement;
    note.value = 'By phone';
    note.dispatchEvent(new Event('input'));
    await vi.waitFor(() => expect(harness.fixture.nativeElement.textContent).toContain('8 of 500'));

    await backAnd('Stay');
    await vi.waitFor(() => expect(location.path()).toBe(SECOND));
    await backAnd('Leave');
    await vi.waitFor(() => expect(router.url).toBe('/cases'));
    server.expectNone(`/api${FIRST}`);
  });
});
