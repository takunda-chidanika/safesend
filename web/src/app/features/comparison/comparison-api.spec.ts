import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ComparisonApi } from './comparison-api';

describe('ComparisonApi', () => {
  it('reads the comparison, without parameters', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const server = TestBed.inject(HttpTestingController);
    TestBed.inject(ComparisonApi).read().subscribe();
    const { request } = server.expectOne('/api/fraud/comparison');
    expect([request.method, request.urlWithParams]).toEqual(['GET', '/api/fraud/comparison']);
    server.verify();
  });
});
