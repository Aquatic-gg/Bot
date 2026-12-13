-- Support tickets: one private thread each. People are referenced through subject ids only, so erasing a Discord id leaves the rows intact.
CREATE TABLE tickets (
    id                   BIGSERIAL PRIMARY KEY,
    opener_subject       BIGINT      NOT NULL CONSTRAINT fk_tickets_opener_subject__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    product_id           BIGINT      NOT NULL CONSTRAINT fk_tickets_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    thread_id            BIGINT,
    status               VARCHAR(8)  NOT NULL,
    priority             VARCHAR(8)  NOT NULL,
    license_inactive     BOOLEAN     NOT NULL DEFAULT FALSE,
    mc_version           VARCHAR(16) NOT NULL,
    server_software      VARCHAR(32) NOT NULL,
    plugin_version       VARCHAR(32) NOT NULL,
    log_link             VARCHAR(200),
    opened_at            TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_activity_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    warned_at            TIMESTAMPTZ,
    claimed_by_subject   BIGINT      CONSTRAINT fk_tickets_claimed_by_subject__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    claimed_at           TIMESTAMPTZ,
    first_staff_reply_at TIMESTAMPTZ,
    closed_at            TIMESTAMPTZ,
    closed_by_subject    BIGINT      CONSTRAINT fk_tickets_closed_by_subject__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    close_kind           VARCHAR(16),
    transcript_state     VARCHAR(16) NOT NULL DEFAULT 'NONE',
    rating               SMALLINT,
    rated_at             TIMESTAMPTZ,
    CONSTRAINT tickets_thread_id_unique UNIQUE (thread_id),
    CONSTRAINT tickets_status CHECK (status IN ('PENDING', 'OPEN', 'CLOSED')),
    CONSTRAINT tickets_priority CHECK (priority IN ('BUYER', 'NORMAL')),
    CONSTRAINT tickets_close_kind CHECK (close_kind IN ('STAFF', 'INACTIVITY', 'THREAD_GONE')),
    CONSTRAINT tickets_transcript_state CHECK (transcript_state IN ('NONE', 'PENDING', 'STORED', 'DELIVERED', 'UNDELIVERABLE')),
    CONSTRAINT tickets_rating CHECK (rating BETWEEN 1 AND 5)
);

CREATE INDEX tickets_open_by_opener ON tickets (opener_subject) WHERE status IN ('PENDING', 'OPEN');
CREATE INDEX tickets_activity ON tickets (status, last_activity_at);

-- The transcript belongs to the opener's subject, so a later erasure deletes it by subject.
CREATE TABLE ticket_transcripts (
    ticket_id  BIGINT      NOT NULL CONSTRAINT fk_ticket_transcripts_ticket_id__id REFERENCES tickets (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    subject_id BIGINT      NOT NULL CONSTRAINT fk_ticket_transcripts_subject_id__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    body       TEXT        NOT NULL,
    truncated  BOOLEAN     NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_ticket_transcripts PRIMARY KEY (ticket_id)
);

CREATE INDEX ticket_transcripts_subject ON ticket_transcripts (subject_id);
