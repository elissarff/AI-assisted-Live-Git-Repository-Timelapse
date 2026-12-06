-- A transaction lock makes admission atomic across manual, polling, and webhook requests.
CREATE TABLE resource_limits (
    name TEXT PRIMARY KEY,
    maximum INTEGER NOT NULL CHECK (maximum > 0)
);
INSERT INTO resource_limits VALUES ('refactoring_pending_global', 10000), ('refactoring_pending_repository', 2000);

CREATE FUNCTION enforce_refactoring_queue_capacity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status NOT IN ('PENDING', 'RUNNING') THEN RETURN NEW; END IF;
    IF TG_OP = 'UPDATE' THEN
        IF OLD.status IN ('PENDING', 'RUNNING') THEN RETURN NEW; END IF;
    ELSE
        -- Repeated INSERT ... ON CONFLICT requests must remain idempotent even at capacity.
        IF EXISTS (SELECT 1 FROM refactoring_jobs WHERE repository_id=NEW.repository_id AND commit_sha=NEW.commit_sha)
        THEN RETURN NEW; END IF;
    END IF;
    PERFORM pg_advisory_xact_lock(2149015);
    IF (SELECT COUNT(*) FROM refactoring_jobs WHERE status IN ('PENDING','RUNNING')) >=
            (SELECT maximum FROM resource_limits WHERE name='refactoring_pending_global')
        OR (SELECT COUNT(*) FROM refactoring_jobs WHERE repository_id=NEW.repository_id AND status IN ('PENDING','RUNNING')) >=
            (SELECT maximum FROM resource_limits WHERE name='refactoring_pending_repository') THEN
        RAISE EXCEPTION 'GitLapse analysis queue capacity reached' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER refactoring_queue_capacity BEFORE INSERT OR UPDATE OF status ON refactoring_jobs
FOR EACH ROW EXECUTE FUNCTION enforce_refactoring_queue_capacity();
CREATE INDEX refactoring_jobs_active_capacity ON refactoring_jobs(repository_id) WHERE status IN ('PENDING','RUNNING');
