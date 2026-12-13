-- The showcase channel's messages: one row per slot (`product:<id>`), so a restart edits the same message instead of
-- posting a second one. The hash is of the rendered card, so an unchanged card is never edited.
CREATE TABLE showcase_messages (
    slot         VARCHAR(48) NOT NULL,
    channel_id   BIGINT      NOT NULL,
    message_id   BIGINT      NOT NULL,
    content_hash CHAR(64)    NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT pk_showcase_messages PRIMARY KEY (slot),
    CONSTRAINT showcase_messages_message_id_unique UNIQUE (message_id)
);
