ALTER TABLE app.note_embeddings ADD COLUMN source_hash TEXT, ADD COLUMN summary TEXT;

ALTER TABLE app.notebooks ADD COLUMN use_for_personal_context BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE app.notes ADD COLUMN personal_context BOOLEAN;

CREATE TABLE app.user_memory (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('preference', 'constraint', 'interest', 'tendency', 'recent')),
    content TEXT NOT NULL CHECK (char_length(content) BETWEEN 1 AND 500),
    state TEXT NOT NULL CHECK (state IN ('candidate', 'confirmed', 'dismissed')),
    observed_on DATE NOT NULL,
    source_note_id UUID REFERENCES app.notes(id) ON DELETE CASCADE,
    source_message_id UUID REFERENCES app.conversation_messages(id) ON DELETE SET NULL,
    supporting_messages UUID[] NOT NULL DEFAULT '{}',
    evidence TEXT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX user_memory_owner_idx ON app.user_memory(owner_id, updated_at DESC);
CREATE UNIQUE INDEX user_memory_signal_unique ON app.user_memory(owner_id, kind, lower(content))
    WHERE source_message_id IS NOT NULL;
ALTER TABLE app.user_memory ENABLE ROW LEVEL SECURITY;
CREATE POLICY user_memory_owner ON app.user_memory
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON app.user_memory TO app_business;
    END IF;
END $$;
