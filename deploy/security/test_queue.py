"""Run as a PostgreSQL administrator against a disposable DB, never production."""
from pathlib import Path
import subprocess,concurrent.futures,threading,sys

def main():
    database=sys.argv[1]
    if not database.startswith('gitlapse_security_validation'):raise ValueError('Disposable DB name required')
    base=['psql','-X','-v','ON_ERROR_STOP=1','-d',database,'-At']
    def sql(statement,ok=True):
        result=subprocess.run(base,input=statement,text=True,capture_output=True)
        if ok and result.returncode:raise RuntimeError(result.stderr)
        if not ok and (result.returncode==0 or 'GitLapse analysis queue capacity' not in result.stderr):
            raise RuntimeError('Expected queue-capacity rejection: '+result.stderr)
    sql("CREATE TABLE refactoring_jobs(id BIGSERIAL PRIMARY KEY,repository_id BIGINT NOT NULL,commit_sha TEXT NOT NULL,status TEXT DEFAULT 'PENDING',UNIQUE(repository_id,commit_sha));")
    sql(Path(sys.argv[2]).read_text())
    sql("UPDATE resource_limits SET maximum=2 WHERE name='refactoring_pending_global'; UPDATE resource_limits SET maximum=1 WHERE name='refactoring_pending_repository';")
    sql("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES(1,'a');")
    sql("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES(1,'a') ON CONFLICT DO NOTHING;")
    sql("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES(1,'b');",False)
    sql("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES(2,'b');")
    sql("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES(3,'c');",False)
    sql("UPDATE refactoring_jobs SET status='COMPLETED' WHERE repository_id=1;")
    sql("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES(3,'c');")
    sql("UPDATE refactoring_jobs SET status='PENDING' WHERE repository_id=1;",False)
    sql('TRUNCATE refactoring_jobs; UPDATE resource_limits SET maximum=1;')
    barrier=threading.Barrier(2)
    def insert(repo):
        barrier.wait()
        result=subprocess.run(base,input=f"INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES({repo},'race');",text=True,capture_output=True)
        return result.returncode
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        results=list(pool.map(insert,[1,2]))
    assert sum(r==0 for r in results)==1,results
    print('Queue integration checks passed: per-repo/global caps, idempotency, retry transitions, capacity release, concurrent admission')
if __name__=='__main__':main()
