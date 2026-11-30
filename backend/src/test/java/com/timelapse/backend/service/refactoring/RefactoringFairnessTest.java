package com.timelapse.backend.service.refactoring;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL claim tests; use a disposable database via REFACTORING_TEST_DB_URL. */
class RefactoringFairnessTest {
    private String url;
    private String schema;
    private Connection connection;
    private JdbcTemplate jdbc;

    @BeforeEach void setup() throws Exception {
        url = System.getenv("REFACTORING_TEST_DB_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "Set REFACTORING_TEST_DB_URL to run PostgreSQL scheduling tests");
        connection = DriverManager.getConnection(url);
        schema = "refactoring_fairness_" + UUID.randomUUID().toString().replace("-", "");
        connection.createStatement().execute("CREATE SCHEMA " + schema);
        connection.setSchema(schema);
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        jdbc.execute("CREATE TABLE repositories(id BIGINT PRIMARY KEY, refactoring_claim_token UUID, refactoring_lease_until TIMESTAMPTZ)");
        jdbc.execute("CREATE TABLE refactoring_repository_settings(repository_id BIGINT PRIMARY KEY, enabled BOOLEAN NOT NULL)");
        jdbc.execute("CREATE TABLE refactoring_jobs(id BIGSERIAL PRIMARY KEY, repository_id BIGINT NOT NULL, commit_sha TEXT NOT NULL, requested_explicitly BOOLEAN NOT NULL DEFAULT FALSE, status TEXT NOT NULL DEFAULT 'PENDING', attempts INT NOT NULL DEFAULT 0, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), claim_token UUID, lease_expires_at TIMESTAMPTZ, timeout_seconds INT)");
        ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V11__refactoring_history_turns.sql"));
    }

    @AfterEach void cleanup() throws Exception {
        if (connection != null) {
            try { connection.createStatement().execute("DROP SCHEMA " + schema + " CASCADE"); }
            finally { connection.close(); }
        }
    }

    private void repository(long id, int jobs) {
        jdbc.update("INSERT INTO repositories(id) VALUES (?)", id);
        jdbc.update("INSERT INTO refactoring_repository_settings VALUES (?,TRUE)", id);
        for (int i=0; i<jobs; i++) jdbc.update("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES (?,?)", id, id + "-" + i);
    }
    private Map<String,Object> claim(JdbcTemplate db, boolean manual) {
        var rows = db.queryForList(RefactoringAnalysisService.CLAIM_SQL, manual, UUID.randomUUID());
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }
    private long repo(Map<String,Object> job) { return ((Number)job.get("repository_id")).longValue(); }
    private void finish(Map<String,Object> job) {
        jdbc.update("UPDATE refactoring_jobs SET status='COMPLETED',updated_at=NOW() WHERE id=?", job.get("id"));
        jdbc.update("UPDATE repositories SET refactoring_claim_token=NULL,refactoring_lease_until=NULL WHERE id=?", job.get("repository_id"));
    }

    @Test void hundredRepositoriesEachGetOneTurnBeforeAnyGetsASecond() {
        for (long i=1;i<=100;i++) repository(i, 2);
        Set<Long> served = new HashSet<>();
        for (int i=0;i<100;i++) {
            var job=claim(jdbc,false);
            assertFalse(job.isEmpty());
            assertTrue(served.add(repo(job)), "A repository must not take a second turn ahead of waiting peers");
            finish(job);
        }
        assertEquals(100, served.size());
        assertEquals(1, repo(claim(jdbc,false)));
    }

    @Test void arrivalsJoinBehindWaitingReposAndManualActivityDoesNotChangeTheirTurns() {
        repository(1,3); repository(2,2); repository(3,2);
        finish(claim(jdbc,false)); // repo 1 goes behind repos 2 and 3
        repository(4,1); // new work joins the tail, rather than jumping ahead forever
        jdbc.update("INSERT INTO refactoring_jobs(repository_id,commit_sha,requested_explicitly) VALUES (2,'manual',TRUE)");
        var manual=claim(jdbc,true); assertEquals(2,repo(manual));
        jdbc.update("UPDATE refactoring_jobs SET status='COMPLETED',updated_at=NOW()+INTERVAL '1 day' WHERE id=?",manual.get("id"));
        for(long expected:List.of(2L,3L,1L,4L)) {
            var job=claim(jdbc,false); assertEquals(expected,repo(job)); finish(job);
        }
    }

    @Test void idleRepositoryRejoinsAtTailButWaitingRepositoryKeepsItsPlace() {
        repository(1,1); repository(2,2); repository(3,2);
        finish(claim(jdbc,false));
        long waitingTurn=jdbc.queryForObject("SELECT refactoring_history_turn FROM repositories WHERE id=2",Long.class);
        jdbc.update(RefactoringAnalysisService.JOIN_HISTORY_SQL,2L);
        assertEquals(waitingTurn,jdbc.queryForObject("SELECT refactoring_history_turn FROM repositories WHERE id=2",Long.class));
        repository(4,1);
        jdbc.update(RefactoringAnalysisService.JOIN_HISTORY_SQL,1L);
        jdbc.update("INSERT INTO refactoring_jobs(repository_id,commit_sha) VALUES (1,'new-history')");
        for(long expected:List.of(2L,3L,4L,1L)) {
            var job=claim(jdbc,false); assertEquals(expected,repo(job)); finish(job);
        }
    }

    @Test void concurrentWorkersClaimDifferentReposAndExpiredWorkCanRecover() throws Exception {
        repository(1,2); repository(2,2);
        try (var other=DriverManager.getConnection(url)) {
            other.setSchema(schema);
            var second=new JdbcTemplate(new SingleConnectionDataSource(other,true));
            var start=new CountDownLatch(1);
            var pool=Executors.newFixedThreadPool(2);
            try {
                var a=pool.submit(()->{start.await();return claim(jdbc,false);});
                var b=pool.submit(()->{start.await();return claim(second,false);});
                start.countDown();
                var first=a.get(5,TimeUnit.SECONDS); var next=b.get(5,TimeUnit.SECONDS);
                assertFalse(first.isEmpty()); assertFalse(next.isEmpty());
                assertNotEquals(repo(first),repo(next));
                assertTrue(claim(jdbc,false).isEmpty(), "An active repository cannot use a second history slot");
                jdbc.update("UPDATE repositories SET refactoring_lease_until=NOW()-INTERVAL '1 second' WHERE id=?",repo(first));
                jdbc.update("UPDATE refactoring_jobs SET lease_expires_at=NOW()-INTERVAL '1 second' WHERE id=?",first.get("id"));
                assertEquals(first.get("id"),claim(jdbc,false).get("id"));
            } finally {pool.shutdownNow();}
        }
    }
}
