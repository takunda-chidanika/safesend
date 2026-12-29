import {
  HttpContextToken,
  HttpErrorResponse,
  HttpInterceptorFn,
  HttpRequest,
} from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, from, switchMap, throwError } from 'rxjs';
import { LoginNotRenewed, Session } from './session';

/** Marks a call that nobody asked for. It must never lead to the login page, which would lose a note. */
export const BACKGROUND = new HttpContextToken(() => false);

/** Adds the token to calls to our own API, and to nothing else. */
export const tokenInterceptor: HttpInterceptorFn = (request, next) => {
  if (!isOwnApi(request.url)) return next(request);

  const session = inject(Session);
  const withToken = (token: string): HttpRequest<unknown> =>
    request.clone({ setHeaders: { Authorization: `Bearer ${token}` } });

  if (request.context.get(BACKGROUND)) {
    const token = session.presentToken();
    return token ? next(withToken(token)) : throwError(() => new LoginNotRenewed());
  }
  return from(session.token()).pipe(
    switchMap((token) => next(withToken(token))),
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse && error.status === 401) void session.refused();
      return throwError(() => error);
    }),
  );
};

/** Reads the address as the browser will, so `//other/api/` and `/api/../auth` do not count. */
function isOwnApi(address: string): boolean {
  if (!URL.canParse(address, document.baseURI)) return false;
  const url = new URL(address, document.baseURI);
  return url.origin === location.origin && url.pathname.startsWith('/api/');
}
