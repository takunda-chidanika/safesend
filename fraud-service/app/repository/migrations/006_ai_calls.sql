-- One record for each call to the AI, also a failed one. No existing row changes, and it stays empty without the AI.

CREATE TABLE ai_calls (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Not unique: two copies of the service can both ask about the same payment.
    transfer_id    uuid NOT NULL REFERENCES decisions,
    model          varchar(50) NOT NULL,
    prompt_version varchar(20) NOT NULL,
    -- Exactly what was sent about the payment. The instructions belong to the prompt version.
    input          text NOT NULL,
    -- The text that came back, also if it was not used. Empty if there was none.
    output         varchar(10000) NOT NULL,
    result         varchar(20) NOT NULL CHECK (result IN (
        'USED', 'REFUSED', 'CUT_OFF', 'EMPTY', 'TOO_SLOW', 'NO_CONNECTION', 'KEY_REFUSED', 'LIMIT_REACHED',
        'PROVIDER_ERROR', 'UNREADABLE', 'WRONG_RULES', 'OUTSIDE_LIMITS', 'NOT_PLAIN_TEXT', 'INVENTED_NUMBER',
        'ADVICE')),
    -- The daily job deletes a row by this time.
    started_at     timestamptz NOT NULL,
    duration_ms    integer NOT NULL CHECK (duration_ms >= 0),
    -- Empty if the provider gave none.
    input_tokens   integer,
    output_tokens  integer
);

-- Written and deleted, but never changed, like summaries.
REVOKE ALL ON ai_calls FROM CURRENT_USER;
GRANT SELECT, INSERT, DELETE ON ai_calls TO CURRENT_USER;
