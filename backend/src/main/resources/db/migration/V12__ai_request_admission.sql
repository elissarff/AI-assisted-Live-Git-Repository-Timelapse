-- Short-lived coordination for synchronous HTTP requests; this is not a work queue.
CREATE TABLE ai_request_leases (
 request_key TEXT PRIMARY KEY,
 provider TEXT NOT NULL,
 model TEXT NOT NULL,
 actor_key TEXT NOT NULL,
 kind TEXT NOT NULL,
 owner UUID NOT NULL,
 expires_at TIMESTAMPTZ NOT NULL,
 status TEXT NOT NULL CHECK (status IN ('RUNNING','COMPLETED','FAILED')),
 result JSONB
);
CREATE INDEX ai_request_active ON ai_request_leases(provider, model, expires_at) WHERE status='RUNNING';
ALTER TABLE ai_usage ADD COLUMN actor_key TEXT;
CREATE INDEX ai_usage_quota ON ai_usage(provider, model, created_at);
CREATE INDEX ai_usage_actor_quota ON ai_usage(provider, actor_key, created_at);
CREATE TABLE ai_provider_cooldowns (
 provider TEXT NOT NULL,
 model TEXT NOT NULL,
 until_at TIMESTAMPTZ NOT NULL,
 PRIMARY KEY(provider, model)
);
