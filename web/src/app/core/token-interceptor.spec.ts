import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Session } from './session';
import { tokenInterceptor } from './token-interceptor';

describe('tokenInterceptor', () => {
  const token = vi.fn(async () => 'access-1');
  const refused = vi.fn(async () => undefined);
  let http: HttpClient;
  let server: HttpTestingController;

  beforeEach(() => {
    vi.clearAllMocks();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([tokenInterceptor])),
        provideHttpClientTesting(),
        { provide: Session, useValue: { token, refused } },
      ],
    });
    http = TestBed.inject(HttpClient);
    server = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    server.verify();
    history.replaceState(null, '', '/');
  });

  async function send(url: string) {
    const error = vi.fn();
    http.get(url).subscribe({ error });
    await new Promise((resolve) => setTimeout(resolve));
    return { request: server.expectOne(url), error };
  }

  it.each(['/api/transfers', `${location.origin}/api/accounts?a=b`, '/other/../api/cases'])(
    'sends the token to %s',
    async (url) => {
      const { request } = await send(url);
      expect(request.request.headers.get('Authorization')).toBe('Bearer access-1');
    },
  );

  it.each([
    '//other/api/accounts',
    '/\\other/api/accounts',
    'https://other.example/api/accounts',
    `${location.origin}@other.example/api/accounts`,
    `${location.origin}.other.example/api/accounts`,
    `${location.protocol}//${location.hostname}:9999/api/accounts`,
    '/api.other',
    '/api.other/accounts',
    '/api',
    '/apis/accounts',
    '/API/accounts',
    '/api/../auth/realms/safesend',
    '/api/%2e%2e/auth/realms/safesend',
    '/legal/terms.md',
    '/other?next=/api/accounts',
    '/other#/api/accounts',
    'data:text/plain,/api/accounts',
    'http://',
  ])('does not send the token to %s', async (url) => {
    const { request } = await send(url);
    expect(request.request.headers.has('Authorization')).toBe(false);
    expect(token).not.toHaveBeenCalled();
  });

  it('reads a relative address the way the browser does', async () => {
    history.replaceState(null, '', '/cases/1');
    const { request } = await send('api/accounts');
    expect(request.request.headers.has('Authorization')).toBe(false);
  });

  it('sends nothing at all without a token', async () => {
    token.mockRejectedValueOnce(new Error('no login'));
    const error = vi.fn();
    http.get('/api/accounts').subscribe({ error });
    await new Promise((resolve) => setTimeout(resolve));

    server.expectNone('/api/accounts');
    expect(error).toHaveBeenCalledOnce();
    expect(refused).not.toHaveBeenCalled();
  });

  it('reports a 401 from the API and passes it on, without sending the call again', async () => {
    const { request, error } = await send('/api/accounts');
    request.flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(refused).toHaveBeenCalledOnce();
    expect(error).toHaveBeenCalledOnce();
  });

  it.each([
    ['/api/accounts', 403],
    ['/legal/terms.md', 401],
  ])('does not end the login when %s answers %i', async (url, status) => {
    const { request } = await send(url);
    request.flush('', { status, statusText: 'Refused' });

    expect(refused).not.toHaveBeenCalled();
  });
});
