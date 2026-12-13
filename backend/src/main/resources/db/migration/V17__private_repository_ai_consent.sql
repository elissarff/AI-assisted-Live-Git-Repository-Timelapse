-- No row means disabled for private repositories. Public repositories bypass this setting.
CREATE TABLE ai_repository_consent (
    repository_id BIGINT PRIMARY KEY REFERENCES repositories(id) ON DELETE CASCADE,
    provider VARCHAR(64) NOT NULL,
    notice_version VARCHAR(100) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    accepted_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK (NOT enabled OR accepted_at IS NOT NULL)
);
