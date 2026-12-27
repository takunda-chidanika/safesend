import { computed, inject, Service, signal } from '@angular/core';
import { Router } from '@angular/router';
import { KeycloakLoginOptions, KeycloakTokenParsed } from 'keycloak-js';
import { KEYCLOAK } from './keycloak';

export type Role = 'customer' | 'analyst';

/** A call was not sent, because nobody is logged in any more. */
export class LoginEnded extends Error {
  constructor() {
    super('Your login has ended. Log in again.');
  }
}

/** A call was not sent, because the token has expired and could not be refreshed. */
export class LoginNotRenewed extends Error {
  constructor() {
    super('The login could not be renewed. Try again in a moment.');
  }
}

/** Refresh a token that has less than this many seconds left. */
const MIN_VALIDITY = 30;
/** The token came straight from typing the password if it is at most this many seconds younger. */
const JUST_LOGGED_IN = 60;

/**
 * Who is logged in. keycloak-js does the login and holds the tokens in memory, and this class decides
 * when. Nothing here writes to browser storage. Roles only choose what to show: the services decide.
 */
@Service()
export class Session {
  private readonly keycloak = inject(KEYCLOAK);
  private readonly router = inject(Router);
  // The only address that Keycloak accepts.
  private readonly redirectUri = `${location.origin}/`;

  private readonly claims = signal<KeycloakTokenParsed | undefined>(undefined);
  private readonly leavingPage = signal(false);
  private readonly message = signal<string | undefined>(undefined);

  readonly loggedIn = computed(() => this.claims() !== undefined);
  /** Empty for a person with both roles or none, because the services refuse both. */
  readonly role = computed<Role | undefined>(() => {
    const roles = this.claims()?.realm_access?.roles ?? [];
    const known = (['customer', 'analyst'] as const).filter((role) => roles.includes(role));
    return known.length === 1 ? known[0] : undefined;
  });
  /** The browser is on its way to Keycloak. */
  readonly leaving = this.leavingPage.asReadonly();
  /** Why the last login did not work. */
  readonly problem = this.message.asReadonly();

  /** Finishes a login if the browser has just come back from Keycloak. Never starts one. */
  async start(): Promise<void> {
    try {
      await this.keycloak.init({
        flow: 'standard',
        pkceMethod: 'S256',
        checkLoginIframe: false,
        // The login code stays behind the # and never reaches a server log.
        responseMode: 'fragment',
        // A GET would put the ID token into the address.
        logoutMethod: 'POST',
        redirectUri: this.redirectUri,
      });
      this.claims.set(this.keycloak.tokenParsed);
    } catch {
      await this.forget();
      this.message.set('The login did not work. Try again in a moment.');
    }
  }

  /**
   * The token for one call, refreshed first if needed. There is no timer, so that Keycloak's idle limit
   * works. keycloak-js sends only one refresh at a time.
   */
  async token(): Promise<string> {
    if (this.loggedIn() && !this.leaving()) {
      try {
        const refreshed = await this.keycloak.updateToken(MIN_VALIDITY);
        if (refreshed && this.loggedIn()) this.claims.set(this.keycloak.tokenParsed);
      } catch (error) {
        // Any other failure passes. Leaving the page for it would lose what the person is doing.
        if (isRefused(error)) await this.forget();
        else if (this.loggedIn() && this.keycloak.isTokenExpired()) throw new LoginNotRenewed();
      }
      if (this.loggedIn() && !this.leaving() && this.keycloak.token) return this.keycloak.token;
    }
    // Also drops a token that arrived while the person was logging out.
    await this.forget();
    void this.login();
    throw new LoginEnded();
  }

  /** Opens Keycloak's login page. Keycloak skips the password if it still knows the person. */
  async login(prompt?: KeycloakLoginOptions['prompt']): Promise<void> {
    if (this.leaving()) return;
    this.leavingPage.set(true);
    await this.forget();
    // Without waiting: the browser leaves, and the promise of keycloak-js never ends.
    this.keycloak
      .login({ redirectUri: this.redirectUri, ...(prompt && { prompt }) })
      .catch(() => this.stop('The login did not work. Try again in a moment.'));
  }

  /**
   * The API refused the token, so the person must log in again. Keycloak then asks for the password:
   * otherwise it could send them back at once with a token that is refused again, without end. If they
   * typed it just now, another login would not help either, and they see a message instead.
   */
  async refused(): Promise<void> {
    if (this.leaving() || !this.loggedIn()) return;
    const { iat, auth_time } = this.claims() ?? {};
    if (iat && auth_time && iat - auth_time <= JUST_LOGGED_IN) {
      await this.forget();
      await this.stop(
        'SafeSend did not accept your login. Log in again. If this comes back, try again later.',
      );
    } else {
      await this.login('login');
    }
  }

  /** Ends Keycloak's session too. Otherwise the next person would be logged in without a password. */
  async logout(): Promise<void> {
    if (this.leaving()) return;
    this.leavingPage.set(true);
    try {
      // First, because Keycloak needs the ID token.
      await this.keycloak.logout({ redirectUri: this.redirectUri });
    } finally {
      await this.forget();
    }
  }

  private async forget(): Promise<void> {
    this.claims.set(undefined);
    await this.keycloak.clearToken();
  }

  private async stop(message: string): Promise<void> {
    this.leavingPage.set(false);
    this.message.set(message);
    await this.router.navigateByUrl('/');
  }
}

/** Keycloak answers 400 when a refresh token no longer counts. keycloak-js then clears the tokens too. */
function isRefused(error: unknown): boolean {
  const { response } = (error ?? {}) as { response?: Response };
  return response?.status === 400;
}
