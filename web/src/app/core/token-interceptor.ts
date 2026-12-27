import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, from, switchMap, throwError } from 'rxjs';
import { Session } from './session';

/** Adds the token to calls to our own API, and to nothing else. */
export const tokenInterceptor: HttpInterceptorFn = (request, next) => {
  if (!isOwnApi(request.url)) return next(request);

  const session = inject(Session);
  return from(session.token()).pipe(
    switchMap((token) => next(request.clone({ setHeaders: { Authorization: `Bearer ${token}` } }))),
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
