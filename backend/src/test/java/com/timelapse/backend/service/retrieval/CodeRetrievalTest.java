package com.timelapse.backend.service.retrieval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.git.GitRepositoryService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

@EnabledIfEnvironmentVariable(named = "AI_TEST_DATABASE_URL", matches = ".+")
class CodeRetrievalTest {

    @TempDir
    Path directory;
    HikariDataSource pool;
    JdbcTemplate jdbc;
    CodeIndex index;
    CodeRetrieval retrieval;
    RepositoryEntity repo, other;
    String schema, root, changed, deleted, branch;
    final UUID key = UUID.randomUUID(), otherKey = UUID.randomUUID();

    @BeforeEach
    void setup() throws Exception {
        schema = "retrieval_" + UUID.randomUUID().toString().replace("-", "");
        var config = new HikariConfig();
        config.setJdbcUrl(System.getenv("AI_TEST_DATABASE_URL"));
        config.setUsername(System.getenv().getOrDefault("AI_TEST_DATABASE_USER", "retrieval_test"));
        config.setMaximumPoolSize(4);
        pool = new HikariDataSource(config);
        jdbc = new JdbcTemplate(pool);
        jdbc.execute("CREATE SCHEMA " + schema);
        pool.close();
        config.setConnectionInitSql("SET search_path TO " + schema);
        pool = new HikariDataSource(config);
        jdbc = new JdbcTemplate(pool);
        Flyway.configure().dataSource(pool).schemas(schema).load().migrate();
        try (var git = Git.init().setInitialBranch("main").setDirectory(directory.toFile()).call()) {
            String large = "// ordinary padding for deep source search\n".repeat(650) + "export function requirePermission(user) {\n return true;\n}\n";
            write("Before.ts", large);
            write("unchanged.ts", "export const reusableCache = 1;\n");
            write("node_modules/hidden.ts", "DO_NOT_INDEX_VENDOR");
            write("package-lock.json", "DO_NOT_INDEX_LOCK");
            Files.write(directory.resolve("binary.ts"), new byte[]{1, 0, 2});
            Files.createSymbolicLink(directory.resolve("linked.ts"), Path.of("Before.ts"));
            root = commit(git, "Initial implementation", "2026-01-02T00:00:00Z");
            git.rm().addFilepattern("Before.ts").call();
            write("After.ts", large.replace("return true;", "return user.ownerId;"));
            changed = commit(git, "Fix access bug without refactoring analysis", "2026-01-01T23:59:59Z");
            git.rm().addFilepattern("After.ts").call();
            write("README.md", "Remove obsolete ownership endpoint\n");
            deleted = commit(git, "Remove endpoint", "2026-01-02T23:59:59Z");
            git.checkout().setCreateBranch(true).setName("other").setStartPoint(root).call();
            write("branch.ts", "export function branchOnlySecret() {}\n");
            branch = commit(git, "Separate branch", "2026-01-03T00:00:00Z");
        }
        for (var pair : List.of(Map.entry(key, "one"), Map.entry(otherKey, "two"))) {
            jdbc.update("INSERT INTO repositories(repo_key,name,remote_url,local_git_directory,created_at,updated_at) VALUES (?,?,?,?,now(),now())", pair.getKey(), pair.getValue(), pair.getValue(), directory.resolve(".git").toString());
        }
        var repositories = mock(RepositoryJpaRepository.class);
        repo = entity(1L, key);
        other = entity(2L, otherKey);
        when(repositories.findById(1L)).thenReturn(Optional.of(repo));
        when(repositories.findById(2L)).thenReturn(Optional.of(other));
        when(repositories.findByRepoKey(key)).thenReturn(Optional.of(repo));
        when(repositories.findByRepoKey(otherKey)).thenReturn(Optional.of(other));
        var git = new GitRepositoryService();
        index = new CodeIndex(jdbc, repositories, git, new DataSourceTransactionManager(pool), 1048576);
        retrieval = new CodeRetrieval(repositories, git, jdbc, index);
    }

    RepositoryEntity entity(long id, UUID key) {
        var r = mock(RepositoryEntity.class);
        when(r.getId()).thenReturn(id);
        when(r.getRepoKey()).thenReturn(key);
        when(r.getLocalGitDirectory()).thenReturn(directory.resolve(".git").toString());
        return r;
    }

    void write(String path, String text) throws Exception {
        var file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    String commit(Git git, String message, String date) throws Exception {
        git.add().addFilepattern(".").call();
        var p = new PersonIdent("Test", "test@example.com", Instant.parse(date), ZoneOffset.UTC);
        return git.commit().setMessage(message).setAuthor(p).setCommitter(p).call().name();
    }

    void drain() throws Exception {
        for (int i = 0; i < 1000; i++) {
            if (!index.runOneTurn()) {
                break;
        
            }
        }assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM retrieval_work WHERE status<>'DONE'", Integer.class), () -> jdbc.queryForList("SELECT status,last_error FROM retrieval_work").toString());
    }

    @AfterEach
    void cleanup() {
        if (index != null) {
            index.close();
        
        }if (pool != null) {
            jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
            pool.close();
        }
    }

    @Test
    void indexesDeepSourceOnceAndSharesItAcrossSearchesAndRevisions() throws Exception {
        var initial = retrieval.search(repo, root, "requirePermission", null, false);
        assertTrue(initial.coverage().indexing());
        assertTrue(initial.snippets().isEmpty());
        drain();
        var result = retrieval.search(repo, root, "requirePermission", null, false);
        assertFalse(result.coverage().indexing());
        assertTrue(result.snippets().stream().anyMatch(s -> s.startLine() > 600 && s.text().contains("requirePermission")));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM retrieval_snapshots WHERE path IN ('linked.ts','node_modules/hidden.ts','package-lock.json')", Integer.class));
        int blobs = jdbc.queryForObject("SELECT count(*) FROM retrieval_blobs", Integer.class);
        retrieval.search(repo, root, "strangers access", null, false);
        retrieval.search(repo, root, "reusableCache", null, false);
        drain();
        assertEquals(blobs, jdbc.queryForObject("SELECT count(*) FROM retrieval_blobs", Integer.class));

    }

    @Test
    void searchesAllRangeChangesIncludingDeletedCodeWithoutRefactoringOrRevisionSampling() throws Exception {
        var range = new CodeRetrieval.Range(deleted, null, null, root, deleted);
        retrieval.search(repo, deleted, "owner permission", range, false);
        drain();
        var result = retrieval.search(repo, deleted, "owner permission", range, false);
        assertEquals(3, result.coverage().commitsTotal());
        assertEquals(3, result.coverage().commitsIndexed());
        assertFalse(result.coverage().indexing());
        assertTrue(result.snippets().stream().anyMatch(s -> s.changeSha().equals(changed) && s.text().contains("user.ownerId")));
        assertTrue(result.snippets().stream().anyMatch(s -> s.changeSha().equals(deleted) && s.sha().equals(changed) && s.kind().equals("DELETE") && s.side().equals("BEFORE")));
        assertTrue(retrieval.search(repo, deleted, "owner permission", null, false).snippets().stream().noneMatch(s -> s.path().equals("After.ts")));
        var event = result.snippets().stream().filter(s -> s.changeSha().equals(changed)).toList();
        assertEquals("BEFORE", event.getFirst().side());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM refactoring_jobs", Integer.class));
    }

    @Test
    void scopesNeverLeakOtherBranchesRepositoriesOrFutureCodeAndDatesAreInclusive() throws Exception {
        retrieval.search(repo, branch, "branchOnlySecret", new CodeRetrieval.Range(branch, null, null, root, branch), false);
        retrieval.search(repo, deleted, "owner", new CodeRetrieval.Range(deleted, null, null, root, deleted), false);
        drain();
        assertTrue(retrieval.search(repo, root, "ownerId", null, false).snippets().isEmpty());
        assertTrue(retrieval.search(repo, deleted, "branchOnlySecret", new CodeRetrieval.Range(deleted, null, null, root, deleted), false).snippets().isEmpty());
        assertTrue(retrieval.search(other, deleted, "owner", new CodeRetrieval.Range(deleted, null, null, root, deleted), false).snippets().isEmpty());
        var dates = retrieval.range(repo, new CodeRetrieval.Range(deleted, "2026-01-02", "2026-01-02", null, null));
        assertEquals(List.of(root, deleted), dates.stream().map(CodeRetrieval.Revision::sha).toList());
        assertThrows(ResponseStatusException.class, () -> retrieval.range(repo, new CodeRetrieval.Range(deleted, null, null, deleted, root)));
        assertThrows(ResponseStatusException.class, () -> retrieval.range(repo, new CodeRetrieval.Range(deleted, null, null, root, branch)));
    }

    @Test
    void workerProgressIsResumableAndUnchangedBlobsAreNotReindexedOnNewHeads() throws Exception {
        String head;
        try (var git = Git.open(directory.toFile())) {
            git.checkout().setName("main").call();
            for (int i = 0; i < 45; i++) {
                write("many/File" + i + ".ts", "export const sharedSameBlob = 1;\n");
            
            }head = commit(git, "Many files", "2026-01-04T00:00:00Z");
        }
        index.request(1L, head, true);
        assertTrue(index.runOneTurn());
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM retrieval_work WHERE status='QUEUED'", Integer.class) > 0);
        drain();
        assertEquals(45, jdbc.queryForObject("SELECT count(*) FROM retrieval_snapshots WHERE repository_id=1 AND sha=? AND path LIKE 'many/%'", Integer.class, head));
        assertEquals(1, jdbc.queryForObject("SELECT count(DISTINCT blob_sha) FROM retrieval_snapshots WHERE sha=? AND path LIKE 'many/%'", Integer.class, head));
        int blobs = jdbc.queryForObject("SELECT count(*) FROM retrieval_blobs", Integer.class);
        index.request(1L, head, true);
        drain();
        assertEquals(blobs, jdbc.queryForObject("SELECT count(*) FROM retrieval_blobs", Integer.class));
    }

    @Test
    void rangeTraversalHasNoFormer500CommitCutoff() throws Exception {
        String head = deleted;
        try (var git = Git.open(directory.toFile())) {
            git.checkout().setName("main").call();
            for (int i = 0; i < 502; i++) {
                write("counter.ts", "export const value = " + i + ";");
                head = commit(git, "Counter " + i, "2026-01-05T00:00:00Z");
            }
        }
        assertEquals(505, retrieval.range(repo, new CodeRetrieval.Range(head, null, null, root, head)).size());
    }
}
