-- Persistent round-robin turns, independent of manual jobs and result timestamps.
CREATE SEQUENCE refactoring_history_turn_seq;
ALTER TABLE repositories ADD COLUMN refactoring_history_turn BIGINT;
WITH ordered AS MATERIALIZED (
    SELECT id, nextval('refactoring_history_turn_seq') AS turn
    FROM (SELECT id FROM repositories ORDER BY id) existing
)
UPDATE repositories r SET refactoring_history_turn = ordered.turn FROM ordered WHERE r.id = ordered.id;
ALTER TABLE repositories ALTER COLUMN refactoring_history_turn SET NOT NULL;
ALTER TABLE repositories ALTER COLUMN refactoring_history_turn SET DEFAULT nextval('refactoring_history_turn_seq');
CREATE INDEX repositories_refactoring_history_turn ON repositories(refactoring_history_turn, id);

CREATE INDEX refactoring_jobs_history_ready ON refactoring_jobs(repository_id, status, created_at, id)
WHERE NOT requested_explicitly AND status IN ('PENDING','RUNNING');
