
ALTER TABLE document_chunk
    ADD COLUMN start_offset INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN end_offset INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN metadata JSONB NOT NULL DEFAULT '{}'::jsonb;

ALTER TABLE document_chunk
    ADD CONSTRAINT chk_document_chunk_offsets
        CHECK (
            start_offset >= 0
                AND end_offset >= start_offset
            );
