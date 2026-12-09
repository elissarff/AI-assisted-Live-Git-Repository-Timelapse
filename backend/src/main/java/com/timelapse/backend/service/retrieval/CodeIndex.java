package com.timelapse.backend.service.retrieval;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.git.GitRepositoryService;

import jakarta.annotation.PreDestroy;

/**
 * One dedicated local worker; persistent progress and leases are shared across
 * users/instances.
 */
@Service
public class CodeIndex {

    static final int FILES_PER_TURN = 20, CHUNK_LINES = 60, STRIDE = 48;
    private static final Set<String> SKIP = Set.of("node_modules", "vendor", "dist", "build", "target", ".git", ".next", ".venv", "venv", "coverage", "__pycache__", "generated");
    private static final Set<String> EXT = Set.of("java", "kt", "kts", "ts", "tsx", "js", "jsx", "mjs", "cjs", "py", "cs", "go", "rs", "rb", "php", "vue", "svelte", "c", "cpp", "h", "sql", "html", "css", "scss", "sh", "md", "json", "yaml", "yml", "toml", "xml", "properties");
    private final JdbcTemplate jdbc;
    private final RepositoryJpaRepository repositories;
    private final GitRepositoryService git;
    private final TransactionTemplate transactions;
    private final int maxFileBytes;
    @Value("${app.limits.min-free-bytes:2147483648}")
    private long minFreeBytes = 2147483648L;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "local-code-index");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean active = new AtomicBoolean();
    private volatile boolean closed;

    public CodeIndex(JdbcTemplate jdbc, RepositoryJpaRepository repositories, GitRepositoryService git, PlatformTransactionManager manager,
            @Value("${app.retrieval.file-max-bytes:1048576}") int maxFileBytes) {
        this.jdbc = jdbc;
        this.repositories = repositories;
        this.git = git;
        this.transactions = new TransactionTemplate(manager);
        this.maxFileBytes = maxFileBytes;
        if (maxFileBytes < 1024) {
            throw new IllegalArgumentException("Retrieval file limit must be at least 1024 bytes");
        }
    }

    public void request(long repo, String sha, boolean history) {
        for (String kind : history ? List.of("SNAPSHOT", "HISTORY") : List.of("SNAPSHOT")) {
            jdbc.update("INSERT INTO retrieval_work(repository_id,head_sha,kind,next_sha) VALUES (?,?,?,?) ON CONFLICT DO NOTHING", repo, sha, kind, sha);
        }
    }

    public void retry(long repo, String sha) {
        jdbc.update("UPDATE retrieval_work SET status='QUEUED',last_error=NULL,touched_at=now() WHERE repository_id=? AND head_sha=? AND status='FAILED'", repo, sha);
    }

    @Scheduled(fixedDelayString = "${app.retrieval.worker-delay-ms:500}")
    public void dispatch() {
        if (!closed && active.compareAndSet(false, true)) {
            try {
                worker.submit(() -> {
                    try {
                        runOneTurn();
                    } catch (Exception ex) {
                        org.slf4j.LoggerFactory.getLogger(getClass()).warn("Local retrieval worker failed", ex);
                    } finally {
                        active.set(false);
                    }
                });
            } catch (RejectedExecutionException ex) {
                active.set(false);
            }
        }
    }

    public boolean runOneTurn() throws Exception {
        UUID owner = UUID.randomUUID();
        var jobs = jdbc.queryForList("UPDATE retrieval_work SET status='RUNNING',owner=?,lease_until=now()+interval '2 minutes' WHERE id=(SELECT id FROM retrieval_work WHERE status='QUEUED' OR (status='RUNNING' AND lease_until<now()) ORDER BY touched_at,id FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING *", owner);
        if (jobs.isEmpty()) {
            return false;
        }
        var job = jobs.getFirst();
        long id = ((Number) job.get("id")).longValue(), repo = ((Number) job.get("repository_id")).longValue();
        try {
            var entity = repositories.findById(repo).orElse(null);
            if (entity == null) {
                return true;
            }
            if (java.nio.file.Files.getFileStore(Path.of(entity.getLocalGitDirectory())).getUsableSpace() < minFreeBytes) {
                throw new IllegalStateException("Local index paused for disk capacity");
            }
            try (var repository = git.openRepository(Path.of(entity.getLocalGitDirectory())); var walk = new RevWalk(repository)) {
                String sha = (String) job.get("next_sha");
                var commit = walk.parseCommit(ObjectId.fromString(sha));
                int cursor = ((Number) job.get("cursor")).intValue();
                boolean snapshot = "SNAPSHOT".equals(job.get("kind"));
                if (!snapshot && cursor == 0 && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM retrieval_work WHERE repository_id=? AND kind='HISTORY' AND head_sha=? AND status='DONE')", Boolean.class, repo, sha))) {
                    finish(id, owner);
                    return true;
                }
                if (snapshot) {
                    snapshot(repository, commit, repo, id, owner, cursor); 
                }else {
                    history(repository, walk, commit, repo, id, owner, cursor);
                }
            }
        } catch (Exception ex) {
            boolean interrupted = closed || ex instanceof InterruptedException;
            jdbc.update("UPDATE retrieval_work SET status=?,last_error=?,owner=NULL,lease_until=NULL,touched_at=now() WHERE id=? AND owner=?", interrupted ? "QUEUED" : "FAILED", interrupted ? null : "Local index could not finish. Retry indexing.", id, owner);
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Local index job {} failed", id, ex);
        }
        return true;
    }

    private void renew(long id, UUID owner) throws Exception {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        if (jdbc.update("UPDATE retrieval_work SET lease_until=now()+interval '2 minutes' WHERE id=? AND owner=? AND status='RUNNING'", id, owner) != 1) {
            throw new IllegalStateException("Index lease lost");
        }
    }

    private void snapshot(Repository repository, RevCommit commit, long repo, long id, UUID owner, int cursor) throws Exception {
        int position = 0, processed = 0;
        try (var tree = new TreeWalk(repository)) {
            tree.addTree(commit.getTree());
            while (tree.next()) {
                if (tree.isSubtree()) {
                    if (!SKIP.contains(tree.getNameString())) {
                        tree.enterSubtree();
                    
                    }continue;
                }
                if (!regular(tree.getFileMode(0)) || !supported(tree.getPathString())) {
                    continue;
                }
                if (position++ < cursor) {
                    continue;
                }
                renew(id, owner);
                String path = tree.getPathString(), blob = tree.getObjectId(0).name();
                boolean indexed = blob(repository, repo, tree.getObjectId(0));
                if (indexed) {
                    jdbc.update("INSERT INTO retrieval_snapshots(repository_id,sha,path,blob_sha,terms) VALUES (?,?,?,?,to_tsvector('simple',?)) ON CONFLICT DO NOTHING", repo, commit.name(), path, blob, CodeTerms.document(path));
                }
                progress(id, owner, position, indexed);
                if (++processed >= FILES_PER_TURN) {
                    requeue(id, owner);
                    return;
                }
            }
        }
        finish(id, owner);
    }

    private void history(Repository repository, RevWalk walk, RevCommit commit, long repo, long id, UUID owner, int cursor) throws Exception {
        var parent = commit.getParentCount() == 0 ? null : walk.parseCommit(commit.getParent(0));
        jdbc.update("INSERT INTO retrieval_commits(repository_id,sha,parent_sha,committed_at,message) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING", repo, commit.name(), parent == null ? null : parent.name(), java.sql.Timestamp.from(Instant.ofEpochSecond(commit.getCommitTime())), commit.getShortMessage());
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT complete FROM retrieval_commits WHERE repository_id=? AND sha=?", Boolean.class, repo, commit.name()))) {
            try (var diff = new DiffFormatter(java.io.OutputStream.nullOutputStream())) {
                diff.setRepository(repository);
                diff.setDetectRenames(true);
                diff.setBinaryFileThreshold(maxFileBytes);
                var entries = diff.scan(parent == null ? (RevTree) null : parent.getTree(), commit.getTree());
                int end = Math.min(entries.size(), cursor + FILES_PER_TURN);
                for (int i = cursor; i < end; i++) {
                    renew(id, owner);
                    var entry = entries.get(i);
                    var edits = diff.toFileHeader(entry).toEditList();
                    boolean indexed = false;
                    for (boolean after : List.of(false, true)) {
                        String path = after ? entry.getNewPath() : entry.getOldPath();
                        var blobId = (after ? entry.getNewId() : entry.getOldId()).toObjectId();
                        if ((!after && parent == null) || !supported(path) || !regular(after ? entry.getNewMode() : entry.getOldMode()) || blobId == null) {
                            continue;
                        }
                        if (!blob(repository, repo, blobId)) {
                            continue;
                        
                        }indexed = true;
                        Integer lines = jdbc.queryForObject("SELECT line_count FROM retrieval_blobs WHERE repository_id=? AND blob_sha=?", Integer.class, repo, blobId.name());
                        var ranges = new ArrayList<int[]>();
                        if (edits.isEmpty() || entry.getChangeType() != DiffEntry.ChangeType.MODIFY) {
                            ranges.add(new int[]{1, Math.max(1, lines)}); 
                        }else {
                            for (var edit : edits) {
                                ranges.add(new int[]{Math.max(1, (after ? edit.getBeginB() : edit.getBeginA()) - 7), Math.min(lines, Math.max(1, (after ? edit.getEndB() : edit.getEndA()) + 8))});
                            }
                        }
                        for (var range : ranges) {
                            jdbc.update("INSERT INTO retrieval_changes(repository_id,change_sha,source_sha,path,blob_sha,side,kind,start_line,end_line,terms) VALUES (?,?,?,?,?,?,?,?,?,to_tsvector('simple',?)) ON CONFLICT DO NOTHING", repo, commit.name(), after ? commit.name() : parent.name(), path, blobId.name(), after ? "AFTER" : "BEFORE", entry.getChangeType().name(), range[0], range[1], CodeTerms.document(path + " " + commit.getShortMessage()));
                        }
                    }
                    progress(id, owner, i + 1, indexed);
                }
                if (end < entries.size()) {
                    requeue(id, owner);
                    return;
                }
            }
            jdbc.update("UPDATE retrieval_commits SET complete=TRUE WHERE repository_id=? AND sha=?", repo, commit.name());
        }
        if (parent == null) {
            finish(id, owner); 
        }else {
            jdbc.update("UPDATE retrieval_work SET next_sha=?,cursor=0,status='QUEUED',owner=NULL,lease_until=NULL,touched_at=now() WHERE id=? AND owner=?", parent.name(), id, owner);
        }
    }

    boolean blob(Repository repository, long repo, ObjectId blob) throws Exception {
        var existing = jdbc.queryForList("SELECT line_count FROM retrieval_blobs WHERE repository_id=? AND blob_sha=?", repo, blob.name());
        if (!existing.isEmpty()) {
            return ((Number) existing.getFirst().get("line_count")).intValue() >= 0;
        }
        var loader = repository.open(blob);
        byte[] bytes;
        try (var stream = loader.openStream()) {
            bytes = stream.readNBytes(maxFileBytes);
        }
        for (byte b : bytes) {
            if (b == 0) {
                return skipped(repo, blob);
            }
        }
        String source = new String(bytes, StandardCharsets.UTF_8);
        boolean truncated = loader.getSize() > bytes.length;
        if (truncated) {
            int newline = source.lastIndexOf('\n');
            if (newline < 0) {
                return skipped(repo, blob);
            
            }source = source.substring(0, newline);
        }
        String[] lines = source.split("\\r?\\n", -1);
        var chunks = new ArrayList<Chunk>();
        for (int start = 0; start < lines.length; start += STRIDE) {
            int end = Math.min(lines.length, start + CHUNK_LINES);
            String content = String.join("\n", Arrays.copyOfRange(lines, start, end));
            if (content.getBytes(StandardCharsets.UTF_8).length > 16000) {
                truncated = true;
                continue;
            }
            chunks.add(new Chunk(start + 1, end, content));
            if (end == lines.length) {
                break;
            }
        }
        boolean partial = truncated;
        transactions.executeWithoutResult(status -> {
            // The blob row and all its chunks become visible together. Concurrent jobs share the winner.
            int inserted = jdbc.update("INSERT INTO retrieval_blobs(repository_id,blob_sha,partial,line_count) VALUES (?,?,?,?) ON CONFLICT DO NOTHING", repo, blob.name(), partial, lines.length);
            if (inserted == 0) {
                return;
            }
            jdbc.batchUpdate("INSERT INTO retrieval_chunks(repository_id,blob_sha,start_line,end_line,content,terms) VALUES (?,?,?,?,?,to_tsvector('simple',?))", chunks, 100, (ps, chunk) -> {
                ps.setLong(1, repo);
                ps.setString(2, blob.name());
                ps.setInt(3, chunk.start());
                ps.setInt(4, chunk.end());
                ps.setString(5, chunk.text());
                ps.setString(6, CodeTerms.document(chunk.text()));
            });
        });
        return true;
    }

    private boolean skipped(long repo, ObjectId blob) {
        jdbc.update("INSERT INTO retrieval_blobs(repository_id,blob_sha,partial,line_count) VALUES (?,?,TRUE,-1) ON CONFLICT DO NOTHING", repo, blob.name());
        return false;
    }

    record Chunk(int start, int end, String text) {}

    public static boolean supported(String path) {
        if (path == null || path.equals(DiffEntry.DEV_NULL)) {
            return false;
        }
        for (String segment : path.split("/")) {
            if (SKIP.contains(segment)) {
                return false;
            }
        }
        int dot = path.lastIndexOf('.');
        String name = path.substring(path.lastIndexOf('/') + 1);
        return dot >= 0 && EXT.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT)) && !path.endsWith(".min.js") && !path.endsWith(".d.ts") && !name.endsWith("lock.json") && !name.equals("yarn.lock");
    }

    private static boolean regular(FileMode mode) {
        return FileMode.REGULAR_FILE.equals(mode) || FileMode.EXECUTABLE_FILE.equals(mode);
    }

    private void progress(long id, UUID owner, int cursor, boolean indexed) {
        jdbc.update("UPDATE retrieval_work SET cursor=?,indexed_files=indexed_files+?,skipped_files=skipped_files+? WHERE id=? AND owner=?", cursor, indexed ? 1 : 0, indexed ? 0 : 1, id, owner);
    }

    private void requeue(long id, UUID owner) {
        jdbc.update("UPDATE retrieval_work SET status='QUEUED',owner=NULL,lease_until=NULL,touched_at=now() WHERE id=? AND owner=?", id, owner);
    }

    private void finish(long id, UUID owner) {
        jdbc.update("UPDATE retrieval_work SET status='DONE',owner=NULL,lease_until=NULL,touched_at=now() WHERE id=? AND owner=?", id, owner);
    }

    @PreDestroy
    public void close() {
        closed = true;
        worker.shutdownNow();
    }
}
