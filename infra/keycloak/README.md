# The Keycloak realm

`safesend-realm.json` holds the roles, clients and demo users. The reasons are in [ADR 0006](../../documentation/adr/0006-login-with-keycloak.md).

| User | Role | Password variable |
|---|---|---|
| `customer1`, `customer2` | `customer` | `DEMO_CUSTOMER_PASSWORD` |
| `analyst1` | `analyst` | `DEMO_ANALYST_PASSWORD` |

One client is a service and not a person. `case-service` logs in with its own secret, `CASE_SERVICE_CLIENT_SECRET`, when it asks the fraud service for a summary. Its user `service-account-case-service` is written into the file with the role `internal`, so that it has no other.

## Admin work without the console

The admin console is not open through the published port. Use Keycloak's command line tool inside the container. It reads the administrator's password from the container and saves no token:

```bash
docker compose exec keycloak bash -c 'KC_CLI_PASSWORD=$KCRAW_BOOTSTRAP_ADMIN_PASSWORD /opt/keycloak/bin/kcadm.sh get users \
  --no-config --server http://localhost:8080/auth --realm master --user admin -r safesend --fields username,enabled'
```

## The login page

`themes/safesend` gives Keycloak's own login pages SafeSend's colours. It is one style file and its settings, without templates or scripts, so the pages themselves stay Keycloak's and are corrected with each new version. The colours are a copy of those in the web app's `_theme.scss`. `infra/check_platform.sh` fails if the two differ, or if the theme holds any other file. CI does not run this check for a change only in `web/` or `legal/`, so run it yourself after changing a colour of the web app.

The folder is mounted read-only. After a change to the style file, reload the login page. If nothing changes, restart Keycloak.

## After logout

Keycloak sends the browser only to `http://localhost:8080/`, the same single address as after login. Any other address is refused, so a link to our logout cannot lead to a foreign site.

## Import a changed file, a new demo password or a new secret

**If your database is older than the web app or than the summaries of held payments, do this once.** Without it, the login page keeps Keycloak's colours, or the case service cannot log in and no case gets a summary. `infra/check_platform.sh` tells you if it is needed.

Keycloak imports the realm only if it does not exist, so a restart does not pick up a change. Run this from the root of the repository:

```bash
docker compose stop keycloak
docker compose run --rm keycloak import --file /opt/keycloak/data/import/safesend-realm.json --override true
docker compose up -d --wait keycloak
```

This deletes the realm and creates it again. Changes made by an administrator are lost, everyone must log in again, and the signing keys are new. User IDs stay the same, because the file sets them. Payments are not touched.

It does not change the password of Keycloak's own administrator, which is set only when the database is new.
