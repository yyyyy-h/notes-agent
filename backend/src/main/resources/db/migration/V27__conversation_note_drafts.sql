ALTER TABLE app.note_draft_operations
    ALTER COLUMN term_id DROP NOT NULL,
    ADD COLUMN conversation_id UUID,
    ADD CONSTRAINT note_draft_operation_source
        CHECK ((term_id IS NULL) <> (conversation_id IS NULL));
