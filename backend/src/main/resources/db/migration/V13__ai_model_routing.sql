ALTER TABLE ai_context_results ADD COLUMN generation_model TEXT;
ALTER TABLE ai_provider_cooldowns ADD COLUMN reason TEXT NOT NULL DEFAULT 'TEMPORARY';
