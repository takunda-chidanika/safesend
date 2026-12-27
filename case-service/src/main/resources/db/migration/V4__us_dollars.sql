-- SafeSend now uses US dollars. An amount in rand must not become the same number of dollars, so old cases stop this.
-- Flyway runs the whole file in one transaction, so after a stop nothing has changed.

-- An older copy of the service that still runs cannot open a case in ZAR between the check and the new rule.
LOCK TABLE cases IN ACCESS EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (SELECT FROM cases WHERE currency = 'ZAR') THEN
        -- All in the message, because the service does not log the detail or hint of a database error.
        RAISE EXCEPTION 'There are cases in ZAR, but this version knows only USD. Nothing was changed. Reset the demo data with "docker compose down -v" and start again. This deletes all payments, cases, audit entries and logins.';
    END IF;
END $$;

ALTER TABLE cases
    DROP CONSTRAINT cases_currency_check,
    ADD CONSTRAINT cases_currency_check CHECK (currency = 'USD');
