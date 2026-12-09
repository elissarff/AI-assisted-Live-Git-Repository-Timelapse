-- Local, reusable evidence. No model calls or embedding service are involved.
CREATE TABLE retrieval_blobs (
 repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
 blob_sha TEXT NOT NULL, partial BOOLEAN NOT NULL, line_count INTEGER NOT NULL,
 PRIMARY KEY(repository_id,blob_sha)
);
CREATE TABLE retrieval_chunks (
 repository_id BIGINT NOT NULL, blob_sha TEXT NOT NULL,
 start_line INTEGER NOT NULL, end_line INTEGER NOT NULL, content TEXT NOT NULL,
 terms TSVECTOR NOT NULL,
 PRIMARY KEY(repository_id,blob_sha,start_line),
 FOREIGN KEY(repository_id,blob_sha) REFERENCES retrieval_blobs(repository_id,blob_sha) ON DELETE CASCADE
);
CREATE INDEX retrieval_chunks_terms ON retrieval_chunks USING GIN(terms);
CREATE TABLE retrieval_commits (
 repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
 sha TEXT NOT NULL, parent_sha TEXT, committed_at TIMESTAMPTZ NOT NULL,
 message TEXT NOT NULL, complete BOOLEAN NOT NULL DEFAULT FALSE,
 PRIMARY KEY(repository_id,sha)
);
CREATE TABLE retrieval_snapshots (
 repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
 sha TEXT NOT NULL, path TEXT NOT NULL, blob_sha TEXT NOT NULL, terms TSVECTOR NOT NULL,
 PRIMARY KEY(repository_id,sha,path),
 FOREIGN KEY(repository_id,blob_sha) REFERENCES retrieval_blobs(repository_id,blob_sha) ON DELETE CASCADE
);
CREATE INDEX retrieval_snapshot_terms ON retrieval_snapshots USING GIN(terms);
CREATE TABLE retrieval_changes (
 repository_id BIGINT NOT NULL, change_sha TEXT NOT NULL, source_sha TEXT NOT NULL,
 path TEXT NOT NULL, blob_sha TEXT NOT NULL, side TEXT NOT NULL, kind TEXT NOT NULL,
 start_line INTEGER NOT NULL, end_line INTEGER NOT NULL, terms TSVECTOR NOT NULL,
 PRIMARY KEY(repository_id,change_sha,path,side,start_line),
 FOREIGN KEY(repository_id,change_sha) REFERENCES retrieval_commits(repository_id,sha) ON DELETE CASCADE,
 FOREIGN KEY(repository_id,blob_sha) REFERENCES retrieval_blobs(repository_id,blob_sha) ON DELETE CASCADE
);
CREATE INDEX retrieval_change_scope ON retrieval_changes(repository_id,change_sha);
CREATE INDEX retrieval_change_terms ON retrieval_changes USING GIN(terms);
CREATE TABLE retrieval_work (
 id BIGSERIAL PRIMARY KEY,
 repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
 head_sha TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN ('SNAPSHOT','HISTORY')),
 next_sha TEXT NOT NULL, cursor INTEGER NOT NULL DEFAULT 0,
 status TEXT NOT NULL DEFAULT 'QUEUED', owner UUID, lease_until TIMESTAMPTZ,
 indexed_files INTEGER NOT NULL DEFAULT 0, skipped_files INTEGER NOT NULL DEFAULT 0,
 last_error TEXT, touched_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 UNIQUE(repository_id,head_sha,kind)
);
CREATE INDEX retrieval_work_queue ON retrieval_work(status,touched_at);
