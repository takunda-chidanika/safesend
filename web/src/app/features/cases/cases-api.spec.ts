import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { CasesApi } from './cases-api';

describe('CasesApi', () => {
  let server: HttpTestingController;
  let api: CasesApi;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    server = TestBed.inject(HttpTestingController);
    api = TestBed.inject(CasesApi);
  });

  afterEach(() => server.verify());

  it('asks for the open cases', () => {
    api.open().subscribe();
    expect(server.expectOne('/api/cases?status=OPEN').request.method).toBe('GET');
  });

  it('reads one case', () => {
    api.read('id-1').subscribe();
    expect(server.expectOne('/api/cases/id-1').request.method).toBe('GET');
  });

  it('sends a decision, with the note only in the body', () => {
    api.resolve('id-1', { decision: 'REJECT', note: 'Not him' }).subscribe();
    const { request } = server.expectOne('/api/cases/id-1/resolve');
    expect(request.method).toBe('POST');
    expect(request.body).toEqual({ decision: 'REJECT', note: 'Not him' });
  });
});
