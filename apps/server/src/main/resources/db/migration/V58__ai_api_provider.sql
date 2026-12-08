ALTER TABLE ai_runtime_settings ADD COLUMN provider text NOT NULL DEFAULT 'codex_chatgpt';
ALTER TABLE ai_runtime_settings ADD COLUMN api_base_url text NOT NULL DEFAULT '';
