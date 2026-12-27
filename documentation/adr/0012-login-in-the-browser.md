# 12. Log in from the browser, and keep tokens in memory

**Status:** accepted, 27 December 2026

**Context:** the web app must know who is using it, and send a token with every call. Anything that a page can read, a smuggled script can read too. We do not write our own login code (ADR 0006).

**Decision:** Keycloak's own library, `keycloak-js`, does the login. The password is typed only on Keycloak's page. The app holds the tokens in memory, never in browser storage, and sends them only to `/api/` on its own address.

**What follows from that:**

- **A reload forgets the tokens.** On a page for customers or analysts, Keycloak still knows the person and logs them in again without a password.
- **One value is stored for a moment.** Before the jump to the login page, the library puts a one-time value in local storage, and removes it on the way back. It proves that the answer belongs to this browser. It is not a token. If someone leaves the login page half way, it stays until a later login clears it.
- **Tokens are renewed only when a call needs one.** A tab that nobody uses renews nothing, so Keycloak's idle limit works. The payments page updates itself, for a few minutes or while a payment is open, but only until 10 minutes pass without input. Then it stops until the person returns.
- **A short failure does not end the login.** Only a refusal by Keycloak does. Otherwise a lost connection would throw away an unfinished payment together with its idempotency key.
- **Logging out ends every tab.** The tabs tell each other through a channel inside the browser. The message holds no token, ID or name. The same happens after a newer login in another tab, by someone else or by the same person typing the password again.

**Rules for the browser:** NGINX sends a Content-Security-Policy with each page. Scripts, styles, fonts and calls may come only from the same address, and no other site can show ours in a frame. Angular Material adds styles while it runs, so each page gets a random one-time code that allows them. Without the code a style is refused. The code never allows a script.

**The app decides nothing about access.** It hides pages that cannot work for a person. The gateway and the services check every call themselves.

**The limits:**

- A refresh token works once. If Keycloak renews it but the answer is lost, the next attempt is refused and the person must log in again.
- After a reload of `/`, `/terms` or `/privacy` the app looks logged out, while Keycloak may still know the person until its idle limit. The next person at that computer could then enter without a password. On a shared computer, use "Log out" before leaving. If the app already looks logged out, log in again first and then log out.
- Logging out clears the tabs first and then tells Keycloak. If Keycloak cannot be reached, the browser shows an error page and Keycloak still knows the person, as in the point above.
- A tab that starts at the very moment of a logout elsewhere can stay logged in until its access token ends, about 5 minutes.
- An access token stays valid until it ends, also after a logout. No service asks Keycloak about each call (ADR 0006).

**Rejected:** tokens in local or session storage, because any script on the page could take them and they outlive the tab. Checking the login in a hidden frame, because our own browser rules forbid frames and browsers block its cookies more and more. A server that keeps the tokens and gives the browser only a cookie: safer against smuggled scripts, but one more service, and calls would then need protection against other websites.
