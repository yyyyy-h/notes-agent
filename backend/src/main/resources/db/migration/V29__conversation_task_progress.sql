ALTER TABLE app.conversation_messages
    ADD COLUMN task_stages TEXT[] NOT NULL DEFAULT '{}';
