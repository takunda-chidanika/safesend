import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { BACKGROUND } from '../../core/token-interceptor';
import { ProblemsApi, SetAsideEvents } from './problems-api';

const ID = '11111111-3333-4333-8333-333333333333';
const EVENT = {
  id: ID,
  service: 'WALLET',
  position: 'transfer.scored/3/17',
  reason: 'UNREADABLE_EVENT',
  setAsideAt: '2026-12-27T08:00:00.123Z',
  status: 'OPEN',
};
const LIST = { events: [EVENT], openCount: 1, hasMore: false };

describe('ProblemsApi', () => {
  let server: HttpTestingController;
  let api: ProblemsApi;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    server = TestBed.inject(HttpTestingController);
    api = TestBed.inject(ProblemsApi);
  });

  afterEach(() => server.verify());

  function read(answer: unknown) {
    const result: { value?: SetAsideEvents; failed?: boolean } = {};
    api.list().subscribe({
      next: (value) => (result.value = value),
      error: () => (result.failed = true),
    });
    server.expectOne('/api/set-aside-events').flush(answer as object);
    return result;
  }

  it('reads the list', () => {
    expect(read(LIST).value).toEqual(LIST);
  });

  it.each([false, true])('marks a call in the background: %s', (background) => {
    api.list(background).subscribe();
    const { request } = server.expectOne('/api/set-aside-events');
    expect(request.context.get(BACKGROUND)).toBe(background);
  });

  it('keeps codes that it does not know', () => {
    const event = { ...EVENT, service: 'LEDGER', reason: 'TOO_LARGE', status: 'WAITING' };
    expect(read({ ...LIST, events: [event] }).value?.events).toEqual([event]);
  });

  it.each<[string, unknown]>([
    ['nothing', null],
    ['text', 'no'],
    ['no list', { openCount: 0, hasMore: false }],
    ['a count that is text', { ...LIST, openCount: '1' }],
    ['a negative count', { ...LIST, openCount: -1 }],
    ['no hasMore', { events: [], openCount: 0 }],
    ['an event that is null', { ...LIST, events: [null] }],
    ['an ID that is a path', { ...LIST, events: [{ ...EVENT, id: '..' }] }],
    ['a time that is none', { ...LIST, events: [{ ...EVENT, setAsideAt: 'soon' }] }],
    ['a position that is missing', { ...LIST, events: [{ ...EVENT, position: undefined }] }],
  ])('refuses an answer with %s', (_name, answer) => {
    expect(read(answer)).toEqual({ failed: true });
  });

  it('sends one event again, without a body', () => {
    let answer: unknown;
    api.replay(ID).subscribe((event) => (answer = event));
    const call = server.expectOne(`/api/set-aside-events/${ID}/replay`);
    expect([call.request.method, call.request.body]).toEqual(['POST', null]);
    call.flush({ ...EVENT, status: 'SENDING' }, { status: 202, statusText: 'Accepted' });
    expect(answer).toEqual({ ...EVENT, status: 'SENDING' });
  });

  it('refuses another event as the answer', () => {
    let failed = false;
    api.replay(ID).subscribe({ error: () => (failed = true) });
    server
      .expectOne(`/api/set-aside-events/${ID}/replay`)
      .flush({ ...EVENT, id: '22222222-3333-4333-8333-333333333333' });
    expect(failed).toBe(true);
  });
});
