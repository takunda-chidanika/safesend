import Keycloak, { KeycloakTokenParsed } from 'keycloak-js';

/** A token with a readable body and no real signature. The browser never checks signatures. */
export function fakeToken(claims: Partial<KeycloakTokenParsed> & Record<string, unknown>): string {
  const part = (value: object) =>
    btoa(JSON.stringify(value)).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '');
  return `${part({ alg: 'none' })}.${part(claims)}.signature`;
}

export function claimsFor(...roles: string[]): KeycloakTokenParsed {
  const now = Math.floor(Date.now() / 1000);
  return { sub: 'user-1', iat: now, exp: now + 300, auth_time: now, realm_access: { roles } };
}

/** Stands in for keycloak-js where a test is about our own code and not about the login itself. */
export class FakeKeycloak {
  token?: string;
  tokenParsed?: KeycloakTokenParsed;
  idToken?: string;

  readonly init = vi.fn(async () => this.token !== undefined);
  // Like the real one: the browser leaves the page, so the promise never ends.
  readonly login = vi.fn((_options?: object) => new Promise<void>(() => undefined));
  readonly logout = vi.fn(async (_options?: object) => undefined);
  readonly isTokenExpired = vi.fn(() => false);
  readonly updateToken = vi.fn(async (_minValidity: number) => false);
  readonly clearToken = vi.fn(async () => {
    this.token = this.tokenParsed = this.idToken = undefined;
  });

  loggedInAs(...roles: string[]): this {
    this.tokenParsed = claimsFor(...roles);
    this.token = 'access-1';
    this.idToken = 'id-1';
    return this;
  }

  asKeycloak(): Keycloak {
    return this as unknown as Keycloak;
  }
}
