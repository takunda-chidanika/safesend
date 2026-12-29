# SafeSend web app

The Angular app: login, menu, legal pages, the payments screen, the review queue for cases, the comparison of the old and new fraud rules, and the set-aside events (Problems). The design rules are in [web-design.md](../documentation/web-design.md).

## Commands

Use Node 24.24.0, and run everything in this folder.

| Command | What it does |
|---|---|
| `npm ci` | Installs exactly the versions in `package-lock.json` |
| `npm test -- --watch=false` | Runs the tests, without a browser |
| `npm run build` | Checks colours and legal texts, then builds into `dist/safesend-web/browser/` |
| `npm start` | Runs the app at `http://localhost:4200` and reloads it after a change |

The build copies the terms and the privacy notice from `../legal`. Set `LEGAL_DIR` to take them from another folder. Never edit the copies in `public/legal/`.

## Working on it

`npm start` is enough for everything that needs no login. It passes `/api` and `/auth` on to SafeSend at `http://localhost:8080`.

**You cannot log in at port 4200.** Keycloak sends people back only to `http://localhost:8080/`, and shows an error for any other address. That is on purpose: a longer list of addresses gives a stolen login more places to go. So for a page behind the login:

- Write tests. They replace Keycloak with `FakeKeycloak` in `src/testing/fake-keycloak.ts`.
- To see it in the browser, build it into SafeSend's load balancer and open `http://localhost:8080`.
- After a change to a text or a button, also run `bash infra/demo/story.sh` from the root of the repository. It plays the whole story in a real browser, and finds most things by the words on the page.

## Login and tokens

- `keycloak-js` does the whole login, and only `src/app/core/session.ts` uses it. The password is typed on Keycloak's page.
- Tokens are only in memory. A reload forgets them. On a page for customers or analysts, Keycloak then logs the person in again without a password. The start page and the legal pages do not ask Keycloak, so there the app looks logged out.
- A token is refreshed only when a call needs one, never by a timer. So an unattended tab does not keep the login alive, and Keycloak's own idle limit works. The payments page updates by itself, but it stops after 10 minutes without input.
- The number beside Problems in the menu is asked for once a minute. That call is marked `BACKGROUND`: it uses the present token while it is valid and never refreshes it, so it neither extends the login nor leads to the login page. After the token has expired, the number stays as it is until something the person does refreshes it.
- Only a refusal by Keycloak ends the login. If a refresh fails for another reason, such as a lost connection, the person stays logged in and on the page. Calls use the current token while it is valid. After that they fail with `LoginNotRenewed`, and the next call tries again.
- One failure looks like a refusal: if Keycloak handled a refresh but its answer was lost, the refresh token is used up. The next refresh is then refused and the login ends.
- The tabs of a browser share one login. After a logout, or a newer login, the other tabs forget everything and go to the start page. They tell each other through a `BroadcastChannel`: the word `logout`, or the time when the password was typed. Never a token, an ID or a name.
- During the jump to the login page, `keycloak-js` keeps a one-time value in local storage. It is not a token. Our own code never uses browser storage.
- `token-interceptor.ts` adds the token to calls to `/api/` on the same address, and to nothing else. Screens just use `HttpClient`.
- The menu and the guards only choose what to show. The services decide what is allowed.

## Rules of the browser

NGINX forbids inline scripts, and inline styles without a random code. It writes that code into `index.html` in place of `CSP_NONCE_PLACEHOLDER`. So do not add `style="..."` or `onclick="..."` to `index.html`, or a `<base>` tag.
