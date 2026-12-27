import { bootstrapApplication } from '@angular/platform-browser';
import { App } from './app/app';
import { appConfig } from './app/app.config';
import { reloadAfterBackButton } from './app/core/back-button';

reloadAfterBackButton(window, () => location.reload());

bootstrapApplication(App, appConfig).catch((error: unknown) => console.error(error));
