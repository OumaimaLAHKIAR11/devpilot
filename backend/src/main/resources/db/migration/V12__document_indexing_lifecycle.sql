ALTER TABLE knowledge_document
    DROP CONSTRAINT knowledge_document_status_check;

ALTER TABLE knowledge_document
    ADD CONSTRAINT chk_knowledge_document_status
        CHECK (
            status IN (
                'RECEIVED',
                'EXTRACTED',
                'INDEXING',
                'INDEXED',
                'INDEXING_FAILED',
                'FAILED'
            )
        );
