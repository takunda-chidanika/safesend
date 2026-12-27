import { InjectionToken } from '@angular/core';
import Keycloak from 'keycloak-js';

/** Keycloak's own library. Only `Session` uses it, so tokens are in one place. */
export const KEYCLOAK = new InjectionToken<Keycloak>('Keycloak', {
  factory: () =>
    new Keycloak({
      url: `${location.origin}/auth`,
      realm: 'safesend',
      clientId: 'safesend-web',
    }),
});
