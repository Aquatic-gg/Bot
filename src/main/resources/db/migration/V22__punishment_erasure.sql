-- Active enforcement outlives erasure. Its final audit entry still belongs to the original subject.
ALTER TABLE punishments ADD COLUMN erased_subject BIGINT
    CONSTRAINT fk_punishments_erased_subject__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT;
