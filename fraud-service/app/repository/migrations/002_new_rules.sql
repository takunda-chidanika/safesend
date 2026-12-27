-- The new fraud rules and the three modes, see ADR 0008. Rows from before stay as they are.
-- A CHECK passes when its result is NULL, so every rule below handles missing values itself.

ALTER TABLE decisions
    DROP CONSTRAINT decisions_final_decision_check,
    DROP CONSTRAINT decisions_decided_by_check,
    DROP CONSTRAINT decisions_mode_check,
    DROP CONSTRAINT the_old_rule_decides,
    -- What the new rules said themselves, before the safeguard.
    ADD COLUMN new_decision varchar(10) CHECK (new_decision IN ('APPROVE', 'REVIEW', 'BLOCK')),
    ADD COLUMN new_score    integer CHECK (new_score >= 0),
    ADD COLUMN new_reasons  text[],
    -- Only in SHADOW: the new rules gave no result, and the old one was used without them.
    ADD COLUMN new_failed   boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT known_final_decision CHECK (final_decision IN ('APPROVE', 'REVIEW', 'BLOCK')),
    ADD CONSTRAINT known_mode CHECK (mode IN ('LEGACY', 'SHADOW', 'LIVE')),
    ADD CONSTRAINT the_mode_says_who_decides CHECK (decided_by = CASE mode WHEN 'LIVE' THEN 'NEW' ELSE 'OLD' END),
    ADD CONSTRAINT the_new_result_is_complete CHECK (num_nulls(new_decision, new_score, new_reasons) IN (0, 3)),
    ADD CONSTRAINT the_new_result_fits_the_mode CHECK (
        CASE mode
            WHEN 'LIVE' THEN new_decision IS NOT NULL AND NOT new_failed
            WHEN 'SHADOW' THEN (new_decision IS NULL) = new_failed
            ELSE new_decision IS NULL AND NOT new_failed
        END),
    ADD CONSTRAINT a_new_review_or_block_has_a_reason CHECK (
        new_decision IS NULL OR new_decision = 'APPROVE' OR cardinality(new_reasons) > 0),
    -- The second line is the safeguard: what the old rule sends to a person is never approved.
    ADD CONSTRAINT the_right_rules_decide CHECK (
        CASE
            WHEN mode = 'LIVE' AND new_decision = 'APPROVE' AND old_decision = 'REVIEW' THEN final_decision = 'REVIEW'
            WHEN mode = 'LIVE' THEN final_decision IS NOT DISTINCT FROM new_decision
            ELSE final_decision = old_decision
        END);

CREATE INDEX transfer_history_by_sender ON transfer_history (sender_account_id, requested_at);

-- Holds every reason of a decision, separated by commas. Old rows have one code, which is the same form.
ALTER TABLE audit_log
    DROP CONSTRAINT audit_log_outcome_check,
    DROP CONSTRAINT reviews_have_a_reason,
    ALTER COLUMN reason_code TYPE text,
    ADD CONSTRAINT known_outcome CHECK (outcome IN ('APPROVE', 'REVIEW', 'BLOCK', 'REPUBLISHED')),
    ADD CONSTRAINT reason_codes_are_a_list CHECK (reason_code ~ '^[A-Z][A-Z0-9_]*(,[A-Z][A-Z0-9_]*)*$'),
    ADD CONSTRAINT reasons_fit_the_outcome CHECK (
        CASE outcome
            WHEN 'APPROVE' THEN true
            WHEN 'REPUBLISHED' THEN reason_code IS NULL
            ELSE reason_code IS NOT NULL
        END);
