-- Audit log: append-only record of every staff or system write. People are referenced through a pseudonymous subject id.
CREATE TABLE subjects (
    id              BIGSERIAL PRIMARY KEY,
    discord_user_id BIGINT UNIQUE
);

CREATE TABLE audit_log (
    id               BIGSERIAL PRIMARY KEY,
    occurred_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actor_kind       VARCHAR(8)   NOT NULL,
    actor_subject    BIGINT       CONSTRAINT fk_audit_log_actor_subject__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    actor_source     VARCHAR(40),
    action           VARCHAR(80)  NOT NULL,
    target_kind      VARCHAR(16)  NOT NULL,
    target_id        BIGINT       NOT NULL,
    affected_subject BIGINT       CONSTRAINT fk_audit_log_affected_subject__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    reason           VARCHAR(500) NOT NULL,
    before_state     TEXT,
    after_state      TEXT,
    CONSTRAINT audit_log_actor_shape CHECK (
        (actor_kind = 'STAFF' AND actor_subject IS NOT NULL AND actor_source IS NULL)
        OR (actor_kind = 'SYSTEM' AND actor_source IS NOT NULL AND actor_subject IS NULL)
    ),
    CONSTRAINT audit_log_target_kind CHECK (target_kind IN ('PRODUCT', 'LICENSE', 'USER')),
    CONSTRAINT audit_log_reason_length CHECK (char_length(reason) >= 3)
);

CREATE INDEX audit_log_target ON audit_log (target_kind, target_id, id);
CREATE INDEX audit_log_affected ON audit_log (affected_subject, id);

CREATE FUNCTION audit_log_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' AND current_setting('bot.audit_purge', true) = 'on' THEN
        RETURN OLD;
    END IF;
    RAISE EXCEPTION 'audit_log is append-only: % refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER audit_log_no_change
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_guard();

CREATE TRIGGER audit_log_no_truncate
    BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_guard();

-- The only way rows leave the table: whole rows past the retention horizon, never below 30 days.
CREATE FUNCTION audit_log_purge(keep_days integer) RETURNS bigint LANGUAGE plpgsql AS $$
DECLARE
    removed bigint;
BEGIN
    IF keep_days IS NULL OR keep_days < 30 THEN
        RAISE EXCEPTION 'audit retention below 30 days refused: %', keep_days;
    END IF;
    PERFORM set_config('bot.audit_purge', 'on', true);
    DELETE FROM audit_log WHERE occurred_at < now() - make_interval(days => keep_days);
    GET DIAGNOSTICS removed = ROW_COUNT;
    PERFORM set_config('bot.audit_purge', 'off', true);
    RETURN removed;
END;
$$;
