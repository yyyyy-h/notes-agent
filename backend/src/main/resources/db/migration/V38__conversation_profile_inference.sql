ALTER TABLE app.user_memory
    ADD COLUMN profile_topic TEXT,
    ADD COLUMN profile_evidence JSONB NOT NULL DEFAULT '[]'::jsonb;

CREATE UNIQUE INDEX user_memory_profile_candidate ON app.user_memory (owner_id, profile_topic)
    WHERE profile_topic IS NOT NULL AND state = 'candidate';

DROP INDEX app.user_memory_signal_unique;
CREATE UNIQUE INDEX user_memory_signal_unique ON app.user_memory (owner_id, kind, lower(content))
    WHERE source_message_id IS NOT NULL AND profile_topic IS NULL;

CREATE INDEX conversation_messages_profile_sample
    ON app.conversation_messages (owner_id, created_at DESC, id DESC) WHERE role = 'you';
