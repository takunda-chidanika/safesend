import { APP_BASE_HREF } from '@angular/common';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import {
  ApplicationConfig,
  inject,
  provideAppInitializer,
  provideBrowserGlobalErrorListeners,
} from '@angular/core';
import { provideRouter } from '@angular/router';
import { routes } from './app.routes';
import { registerIcons } from './core/icons';
import { Session } from './core/session';
import { tokenInterceptor } from './core/token-interceptor';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    { provide: APP_BASE_HREF, useValue: '/' },
    provideHttpClient(withInterceptors([tokenInterceptor])),
    provideAppInitializer(registerIcons),
    // Before the router starts, so that the guards know who is logged in.
    provideAppInitializer(() => inject(Session).start()),
    provideRouter(routes),
  ],
};
