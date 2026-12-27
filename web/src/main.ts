import { bootstrapApplication } from '@angular/platform-browser';
import { App } from './app/app';
import { appConfig } from './app/app.config';

// The Back button can bring back a page with everything that was on it, also after a logout.
addEventListener('pageshow', (event) => {
  if (event.persisted) location.reload();
});

bootstrapApplication(App, appConfig).catch((error: unknown) => console.error(error));
