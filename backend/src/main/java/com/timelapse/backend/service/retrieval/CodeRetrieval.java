package com.timelapse.backend.service.retrieval;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.revwalk.RevWalk;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.git.GitRepositoryService;

/**
 * Local source-candidate retrieval for current-commit and history search.
 */
@Service
public class CodeRetrieval {

    public record Range(String head, String from, String to, String fromSha, String toSha) {}

    public record Revision(String sha, String parent, String date, String message, long time) {}

    public record Snippet(String sha, String path, int startLine, int endLine, String text, String changeSha, String kind, String side, String date, String message, double score) {

        public Snippet {
            if (text.endsWith("\n") && endLine > startLine) {
                text = text.substring(0, text.length() - 1);
                endLine--;
            }
        }
    }

    public record Coverage(boolean indexing, boolean failed, int commitsIndexed, int commitsTotal, int filesIndexed, int skippedFiles, boolean partial, String version) {}

    public record Result(String scope, String sha, String query, List<Snippet> snippets, Coverage coverage) {}
    private final RepositoryJpaRepository repositories;
    private final GitRepositoryService git;
    private final JdbcTemplate jdbc;
    private final CodeIndex index;
    private final Map<String, List<Revision>> histories = Collections.synchronizedMap(new LinkedHashMap<>(64, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<Revision>> e) {
            return size() > 64;
        }
    });

    public CodeRetrieval(RepositoryJpaRepository repositories, GitRepositoryService git, JdbcTemplate jdbc, CodeIndex index) {
        this.repositories = repositories;
        this.git = git;
        this.jdbc = jdbc;
        this.index = index;
    }

    public RepositoryEntity require(UUID key) {
        return repositories.findByRepoKey(key).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository not found"));
    }

    public void verify(RepositoryEntity repo, String sha) throws Exception {
        if (!fullSha(sha)) {
            throw bad("Supply a full commit SHA");
        }
        try (var repository = git.openRepository(Path.of(repo.getLocalGitDirectory())); var walk = new RevWalk(repository)) {
            walk.parseCommit(ObjectId.fromString(sha));
        } catch (org.eclipse.jgit.errors.MissingObjectException | org.eclipse.jgit.errors.IncorrectObjectTypeException ex) {
            throw bad("Commit is unavailable in this repository");
        }
    }

    public Result search(RepositoryEntity repo, String sha, String query, Range range, boolean retry) throws Exception {
        if (query == null || query.isBlank() || query.length() > 600) {
            throw bad("Supply a question of 1–600 characters");
        }
        verify(repo, range == null ? sha : range.head());
        var revisions = range == null ? List.<Revision>of() : range(repo, range);
        String head = (range == null ? sha : range.head()).toLowerCase(Locale.ROOT);
        index.request(repo.getId(), head, range != null);
        if (retry) {
            index.retry(repo.getId(), head);
        }
        String terms = CodeTerms.query(query);
        var snippets = terms.isBlank() ? List.<Snippet>of() : range == null ? select(snapshot(repo.getId(), head, terms), 24) : changes(repo.getId(), revisions, terms);
        var coverage = coverage(repo.getId(), head, revisions);
        return new Result(range == null ? "COMMIT" : "HISTORY", head, query, List.copyOf(snippets), coverage);
    }

    private List<Snippet> snapshot(long repo, String sha, String terms) {
        return jdbc.query("""
            SELECT s.path,s.blob_sha,c.start_line,c.end_line,c.content,
              ts_rank_cd(c.terms,to_tsquery('simple',?)) + 0.2*ts_rank_cd(s.terms,to_tsquery('simple',?)) AS score
            FROM retrieval_snapshots s JOIN retrieval_chunks c ON c.repository_id=s.repository_id AND c.blob_sha=s.blob_sha
            WHERE s.repository_id=? AND s.sha=? AND (c.terms @@ to_tsquery('simple',?) OR s.terms @@ to_tsquery('simple',?))
            ORDER BY score DESC,s.path,c.start_line LIMIT 80
            """, (rs, n) -> new Snippet(sha, rs.getString("path"), rs.getInt("start_line"), rs.getInt("end_line"), rs.getString("content"), sha, "SNAPSHOT", "AFTER", "", "", rs.getDouble("score")), terms, terms, repo, sha, terms, terms);
    }

    private List<Snippet> changes(long repo, List<Revision> revisions, String terms) {
        String[] shas = revisions.stream().map(Revision::sha).toArray(String[]::new);
        var found = jdbc.query("""
            SELECT o.source_sha,o.change_sha,o.path,o.kind,o.side,c.start_line,c.end_line,c.content,r.message,r.committed_at,
              ts_rank_cd(c.terms,to_tsquery('simple',?)) + 0.2*ts_rank_cd(o.terms,to_tsquery('simple',?)) AS score
            FROM retrieval_changes o JOIN retrieval_commits r ON r.repository_id=o.repository_id AND r.sha=o.change_sha
            JOIN retrieval_chunks c ON c.repository_id=o.repository_id AND c.blob_sha=o.blob_sha AND c.start_line<=o.end_line AND c.end_line>=o.start_line
            WHERE o.repository_id=? AND o.change_sha=ANY(?::text[]) AND r.complete=TRUE
              AND (c.terms @@ to_tsquery('simple',?) OR o.terms @@ to_tsquery('simple',?))
            ORDER BY score DESC,r.committed_at,o.change_sha,o.path,o.side,c.start_line LIMIT 100
            """, (rs, n) -> new Snippet(rs.getString("source_sha"), rs.getString("path"), rs.getInt("start_line"), rs.getInt("end_line"), rs.getString("content"), rs.getString("change_sha"), rs.getString("kind"), rs.getString("side"), rs.getTimestamp("committed_at").toInstant().atOffset(ZoneOffset.UTC).toLocalDate().toString(), rs.getString("message"), rs.getDouble("score")), terms, terms, repo, shas, terms, terms);
        var order = new HashMap<String, Integer>();
        for (int i = 0; i < revisions.size(); i++) {
            order.put(revisions.get(i).sha(), i);
        }
        var diverse = select(found, 24);
        diverse.sort(Comparator.comparingInt((Snippet s) -> order.getOrDefault(s.changeSha(), Integer.MAX_VALUE)).thenComparingInt(s -> s.side().equals("BEFORE") ? 0 : 1).thenComparing(Snippet::path));
        return diverse;
    }

    static List<Snippet> select(List<Snippet> snippets, int limit) {
        var chosen = new ArrayList<Snippet>();
        var perSource = new HashMap<String, Integer>();
        var seen = new HashSet<String>();
        for (var snippet : snippets) {
            String key = snippet.sha() + ":" + snippet.path() + ":" + snippet.changeSha() + ":" + snippet.side();
            String exact = key + ":" + snippet.startLine();
            if (perSource.getOrDefault(key, 0) >= 2 || !seen.add(exact)) {
                continue;
            }
            chosen.add(snippet);
            perSource.merge(key, 1, Integer::sum);
            if (chosen.size() == limit) {
                break;
            }
        }
        return chosen;
    }

    public Coverage coverage(long repo, String head, List<Revision> revisions) {
        boolean history = !revisions.isEmpty();
        var jobs = jdbc.queryForList("SELECT kind,status,indexed_files,skipped_files FROM retrieval_work WHERE repository_id=? AND head_sha=?", repo, head);
        boolean indexing = jobs.stream().filter(j -> history || "SNAPSHOT".equals(j.get("kind"))).anyMatch(j -> Set.of("QUEUED", "RUNNING").contains(j.get("status")));
        boolean failed = jobs.stream().filter(j -> history || "SNAPSHOT".equals(j.get("kind"))).anyMatch(j -> "FAILED".equals(j.get("status")));
        int indexed, files, skipped;
        if (history) {
            String[] shas = revisions.stream().map(Revision::sha).toArray(String[]::new);
            indexed = jdbc.queryForObject("SELECT count(*) FROM retrieval_commits WHERE repository_id=? AND sha=ANY(?::text[]) AND complete=TRUE", Integer.class, repo, shas);
            files = jdbc.queryForObject("SELECT count(DISTINCT (change_sha,path,side)) FROM retrieval_changes WHERE repository_id=? AND change_sha=ANY(?::text[])", Integer.class, repo, shas);
        } else {
            indexed = 0;
            files = jdbc.queryForObject("SELECT count(*) FROM retrieval_snapshots WHERE repository_id=? AND sha=?", Integer.class, repo, head);
        }
        skipped = jobs.stream().filter(j -> history ? "HISTORY".equals(j.get("kind")) : "SNAPSHOT".equals(j.get("kind"))).mapToInt(j -> ((Number) j.get("skipped_files")).intValue()).sum();
        boolean truncated = history ? Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM retrieval_changes o JOIN retrieval_blobs b USING(repository_id,blob_sha) WHERE o.repository_id=? AND o.change_sha=ANY(?::text[]) AND b.partial=TRUE)", Boolean.class, repo, revisions.stream().map(Revision::sha).toArray(String[]::new))) : Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM retrieval_snapshots s JOIN retrieval_blobs b USING(repository_id,blob_sha) WHERE s.repository_id=? AND s.sha=? AND b.partial=TRUE)", Boolean.class, repo, head));
        String version = (indexing ? "BUILDING" : "READY") + ":" + indexed + ":" + files + ":" + skipped;
        return new Coverage(indexing, failed, indexed, revisions.size(), files, skipped, indexing || failed || skipped > 0 || truncated, version);
    }

    public List<Revision> history(RepositoryEntity repo, String head) throws Exception {
        String key = repo.getId() + ":" + head.toLowerCase(Locale.ROOT);
        var cached = histories.get(key);
        if (cached != null) {
            return cached;
        }
        var result = new ArrayList<Revision>();
        try (var repository = git.openRepository(Path.of(repo.getLocalGitDirectory())); var walk = new RevWalk(repository)) {
            var current = walk.parseCommit(ObjectId.fromString(head));
            while (current != null) {
                String parent = current.getParentCount() == 0 ? null : current.getParent(0).name();
                long time = current.getCommitTime();
                result.add(new Revision(current.name(), parent, Instant.ofEpochSecond(time).atOffset(ZoneOffset.UTC).toLocalDate().toString(), current.getShortMessage(), time));
                current = parent == null ? null : walk.parseCommit(current.getParent(0));
            }
        }
        Collections.reverse(result);
        var immutable = List.copyOf(result);
        histories.put(key, immutable);
        return immutable;
    }

    public List<Revision> range(RepositoryEntity repo, Range range) throws Exception {
        if (range == null || !fullSha(range.head())) {
            throw bad("Supply the branch head SHA");
        }
        boolean dates = range.from() != null || range.to() != null, commits = range.fromSha() != null || range.toSha() != null;
        if (dates == commits) {
            throw bad("Choose either dates or commit IDs");
        }
        var all = history(repo, range.head());
        if (commits) {
            if (!fullSha(range.fromSha()) || !fullSha(range.toSha())) {
                throw bad("Supply full start and end commit SHAs");
            }
            int start = -1, end = -1;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).sha().equalsIgnoreCase(range.fromSha())) {
                    start = i;
                
                }if (all.get(i).sha().equalsIgnoreCase(range.toSha())) {
                    end = i;
            
                }}
            if (start < 0 || end < start) {
                throw bad("Choose an earlier start and later end on this branch's first-parent history");
            }
            return List.copyOf(all.subList(start, end + 1));
        }
        try {
            var from = LocalDate.parse(range.from());
            var to = LocalDate.parse(range.to());
            if (from.isAfter(to)) {
                throw bad("Start date must be on or before end date");
            }
            var selected = all.stream().filter(r -> {
                var date = LocalDate.parse(r.date());
                return !date.isBefore(from) && !date.isAfter(to);
            }).toList();
            if (selected.isEmpty()) {
                throw bad("No commits found in this range");
            
            }return selected;
        } catch (java.time.format.DateTimeParseException | NullPointerException ex) {
            throw bad("Supply valid start and end dates");
        }
    }

    public static boolean fullSha(String sha) {
        return sha != null && sha.matches("[a-fA-F0-9]{40}");
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
