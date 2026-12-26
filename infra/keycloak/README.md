# The Keycloak realm

`safesend-realm.json` holds the roles, clients and demo users. The reasons are in [ADR 0006](../../documentation/adr/0006-login-with-keycloak.md).

| User | Role | Password variable |
|---|---|---|
| `customer1`, `customer2` | `customer` | `DEMO_CUSTOMER_PASSWORD` |
| `analyst1` | `analyst` | `DEMO_ANALYST_PASSWORD` |

## Import a changed file or a new demo password

Keycloak imports the realm only if it does not exist, so a restart does not pick up a change. Run this from the root of the repository:

```bash
docker compose stop keycloak
docker compose run --rm keycloak import --file /opt/keycloak/data/import/safesend-realm.json --override true
docker compose up -d --wait keycloak
```

This deletes the realm and creates it again. Changes made in the admin console are lost, everyone must log in again, and the signing keys are new. User IDs stay the same, because the file sets them. Payments are not touched.

It does not change the password of Keycloak's own administrator, which is set only when the database is new.
