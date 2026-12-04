CREATE TABLE code_element_snapshots (
 id TEXT PRIMARY KEY,
 repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
 commit_sha VARCHAR(40) NOT NULL,
 file_path TEXT NOT NULL,
 kind TEXT NOT NULL CHECK (kind IN ('METHOD','CLASS')),
 signature TEXT NOT NULL,
 start_line INTEGER NOT NULL CHECK (start_line>0),
 end_line INTEGER NOT NULL CHECK (end_line>=start_line),
 start_column INTEGER NOT NULL,
 end_column INTEGER NOT NULL,
 source_hash TEXT
);
CREATE INDEX code_elements_revision ON code_element_snapshots(repository_id,commit_sha,file_path);
CREATE TABLE code_element_links (
 id BIGSERIAL PRIMARY KEY,
 refactoring_id BIGINT NOT NULL REFERENCES detected_refactorings(id) ON DELETE CASCADE,
 repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
 commit_sha VARCHAR(40) NOT NULL,
 from_id TEXT NOT NULL REFERENCES code_element_snapshots(id) ON DELETE CASCADE,
 to_id TEXT NOT NULL REFERENCES code_element_snapshots(id) ON DELETE CASCADE,
 relation TEXT NOT NULL,
 confidence TEXT NOT NULL CHECK (confidence IN ('CONFIRMED','INFERRED')),
 reason TEXT NOT NULL,
 UNIQUE(refactoring_id,from_id,to_id,relation)
);
CREATE INDEX code_links_repository ON code_element_links(repository_id,commit_sha);
CREATE INDEX code_links_from ON code_element_links(from_id);
CREATE INDEX code_links_to ON code_element_links(to_id);
CREATE TABLE code_evolution_projection (
 refactoring_id BIGINT PRIMARY KEY REFERENCES detected_refactorings(id) ON DELETE CASCADE,
 version INTEGER NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
