-- Existing bodies have display names only. New messages have separate, removable author keys.
CREATE TABLE ticket_transcript_parts (
    ticket_id  BIGINT NOT NULL CONSTRAINT fk_ticket_transcript_parts_ticket_id__ticket_id REFERENCES ticket_transcripts (ticket_id) ON DELETE CASCADE ON UPDATE RESTRICT,
    position   INT NOT NULL,
    author_key VARCHAR(64),
    content    TEXT NOT NULL,
    CONSTRAINT pk_ticket_transcript_parts PRIMARY KEY (ticket_id, position)
);

CREATE INDEX ticket_transcript_parts_author ON ticket_transcript_parts (author_key);
