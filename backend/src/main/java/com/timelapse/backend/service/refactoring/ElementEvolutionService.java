package com.timelapse.backend.service.refactoring;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Semaphore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.timelapse.backend.dto.FileContentDto;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.git.GitMiningService;
import com.timelapse.backend.service.git.GitRepositoryService;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.revwalk.RevWalk;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ElementEvolutionService {

    private static final int WINDOW = 500, INDEX_BATCH = 100, MAX_LINKS = 2000;
    private final RepositoryJpaRepository repositories;
    private final GitRepositoryService git;
    private final GitMiningService mining;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ElementEvolutionProjector projector;
    private final TransactionTemplate transactions;
    private final Semaphore indexSlots = new Semaphore(2);

    public record Node(String id, String sha, String filePath, String kind, String signature,
            int startLine, int endLine, int startColumn, int endColumn, String sourceHash) {}

    public record Edge(String id, String fromId, String toId, String commitSha, String relation,
            String confidence, String reason, String refactoringType, String description, String commitMessage) {}

    private record History(List<String> shas, Map<String, String> parents, Map<String, String> messages, Map<String, Integer> rank, boolean partial) {}

    public record Graph(String headSha, List<Node> elements, List<Node> nodes, List<Edge> links,
            Map<String, Object> coverage, boolean partial) {}

    public ElementEvolutionService(RepositoryJpaRepository repositories, GitRepositoryService git, GitMiningService mining,
            JdbcTemplate jdbc, ObjectMapper mapper, ElementEvolutionProjector projector, PlatformTransactionManager manager) {
        this.repositories = repositories;
        this.git = git;
        this.mining = mining;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.projector = projector;
        transactions = new TransactionTemplate(manager);
        transactions.setTimeout(5);
    }

    private RepositoryEntity require(UUID key) {
        return repositories.findByRepoKey(key).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository not found"));
    }

    private History history(RepositoryEntity repo, String head) throws Exception {
        if (head == null || !head.matches("[a-fA-F0-9]{40}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A full head commit SHA is required");
        }
        var shas = new ArrayList<String>();
        Map<String, String> parents = new HashMap<>(), messages = new HashMap<>();
        Map<String, Integer> rank = new HashMap<>();
        try (var repository = git.openRepository(Path.of(repo.getLocalGitDirectory())); var walk = new RevWalk(repository)) {
            var current = walk.parseCommit(ObjectId.fromString(head));
            while (current != null && shas.size() < WINDOW) {
                String sha = current.getName();
                rank.put(sha, shas.size());
                shas.add(sha);
                String message = current.getShortMessage();
                messages.put(sha, message.length() > 250 ? message.substring(0, 250) : message);
                String parent = current.getParentCount() == 0 ? "" : current.getParent(0).getName();
                parents.put(sha, parent);
                current = parent.isEmpty() ? null : walk.parseCommit(current.getParent(0));
            }
            if (current != null) {
                rank.put(current.getName(), shas.size());
            }
            return new History(shas, parents, messages, rank, current != null);
        } catch (org.eclipse.jgit.errors.MissingObjectException | org.eclipse.jgit.errors.IncorrectObjectTypeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Head commit is unavailable");
        }
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static Object[] arguments(long repo, Collection<String> ids) {
        var args = new ArrayList<Object>();
        args.add(repo);
        args.addAll(ids);
        return args.toArray();
    }

    private Map<String, Object> coverage(long repo, History history) {
        var jobs = jdbc.queryForList("SELECT commit_sha,status FROM refactoring_jobs WHERE repository_id=? AND commit_sha IN (" + placeholders(history.shas().size()) + ")", arguments(repo, history.shas()));
        long complete = jobs.stream().filter(j -> "COMPLETED".equals(j.get("status"))).count();
        long failed = jobs.stream().filter(j -> "FAILED".equals(j.get("status"))).count();
        Long remaining = jdbc.queryForObject("SELECT count(*) FROM detected_refactorings d JOIN refactoring_jobs j ON j.id=d.job_id LEFT JOIN code_evolution_projection p ON p.refactoring_id=d.id AND p.version=1 WHERE j.repository_id=? AND j.status='COMPLETED' AND j.commit_sha IN (" + placeholders(history.shas().size()) + ") AND p.refactoring_id IS NULL", Long.class, arguments(repo, history.shas()));
        return Map.of("commits", history.shas().size(), "completed", complete, "failed", failed,
                "pending", jobs.size() - complete - failed, "notAnalyzed", history.shas().size() - jobs.size(),
                "unindexedRefactorings", remaining == null ? 0 : remaining,
                "scope", "First-parent history through the selected branch head; at most 500 commits. No detector or AI calls are started here.");
    }

    /**
     * Explicit, bounded backfill from already saved detector results. Never
     * launches mining.
     */
    public Map<String, Object> index(UUID key, String head) throws Exception {
        var repo = require(key);
        var history = history(repo, head);
        if (!indexSlots.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Element history is busy. Try again shortly.");
        }
        try {
            var rows = jdbc.queryForList("SELECT d.id,d.parent_sha,d.type,d.before_locations::text AS before_locations,d.after_locations::text AS after_locations,j.commit_sha FROM detected_refactorings d JOIN refactoring_jobs j ON j.id=d.job_id LEFT JOIN code_evolution_projection p ON p.refactoring_id=d.id AND p.version=1 WHERE j.repository_id=? AND j.status='COMPLETED' AND j.commit_sha IN (" + placeholders(history.shas().size()) + ") AND p.refactoring_id IS NULL ORDER BY d.id LIMIT " + INDEX_BATCH, arguments(repo.getId(), history.shas()));
            var sources = new SourceBudget(repo);
            int indexed = 0;
            for (var row : rows) {
                long refactoring = ((Number) row.get("id")).longValue();
                String sha = (String) row.get("commit_sha"), parent = (String) row.get("parent_sha");
                var links = parent != null && parent.equals(history.parents().get(sha))
                        ? projector.project((String) row.get("type"), mapper.readTree((String) row.get("before_locations")), mapper.readTree((String) row.get("after_locations"))) : List.<ElementEvolutionProjector.Link>of();
                var nodes = new LinkedHashMap<String, Node>();
                for (var link : links) {
                    Node from = node(repo.getId(), parent, link.before(), sources), to = node(repo.getId(), sha, link.after(), sources);
                    nodes.put(from.id(), from);
                    nodes.put(to.id(), to);
                }
                boolean saved = Boolean.TRUE.equals(transactions.execute(status -> {
                    var valid = jdbc.queryForList("SELECT d.id FROM detected_refactorings d JOIN refactoring_jobs j ON j.id=d.job_id WHERE d.id=? AND j.repository_id=? AND j.status='COMPLETED' FOR SHARE OF d,j", refactoring, repo.getId());
                    if (valid.isEmpty()) {
                        return false;
                    }
                    for (var node : nodes.values()) {
                        jdbc.update("INSERT INTO code_element_snapshots(id,repository_id,commit_sha,file_path,kind,signature,start_line,end_line,start_column,end_column,source_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET source_hash=coalesce(code_element_snapshots.source_hash,excluded.source_hash)", node.id(), repo.getId(), node.sha(), node.filePath(), node.kind(), node.signature(), node.startLine(), node.endLine(), node.startColumn(), node.endColumn(), node.sourceHash());
                    }
                    for (var link : links) {
                        jdbc.update("INSERT INTO code_element_links(refactoring_id,repository_id,commit_sha,from_id,to_id,relation,confidence,reason) VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING", refactoring, repo.getId(), sha,
                                ElementEvolutionProjector.identity(repo.getId(), parent, link.before()), ElementEvolutionProjector.identity(repo.getId(), sha, link.after()), link.relation(), link.confidence(), link.reason());
                    }
                    jdbc.update("INSERT INTO code_evolution_projection(refactoring_id,version) VALUES (?,1) ON CONFLICT(refactoring_id) DO UPDATE SET version=1", refactoring);
                    return true;
                }));
                if (saved) {
                    indexed++;
                }
            }
            var result = new LinkedHashMap<String, Object>(coverage(repo.getId(), history));
            result.put("indexedThisRequest", indexed);
            result.put("partial", history.partial());
            result.put("sourceEvidencePartial", sources.partial);
            return result;
        } finally {
            indexSlots.release();
        }
    }

    private Node node(long repo, String sha, ElementEvolutionProjector.Element element, SourceBudget sources) {
        return new Node(ElementEvolutionProjector.identity(repo, sha, element), sha, element.filePath(), element.kind(), element.signature(),
                element.startLine(), element.endLine(), element.startColumn(), element.endColumn(), sources.hash(sha, element));
    }

    private final class SourceBudget {

        private final RepositoryEntity repo;
        private final Map<String, FileContentDto> cache = new HashMap<>();
        private int remaining = 4 * 1024 * 1024;
        private boolean partial;

        SourceBudget(RepositoryEntity repo) {
            this.repo = repo;
        }

        String hash(String sha, ElementEvolutionProjector.Element element) {
            String key = sha + ":" + element.filePath();
            try {
                FileContentDto file = cache.get(key);
                if (file == null) {
                    if (remaining <= 0 || cache.size() >= 64) {
                        partial = true;
                        return null;
                    }
                    int limit = Math.min(remaining, 256000);
                    file = mining.getFileContent(Path.of(repo.getLocalGitDirectory()), sha, element.filePath(), limit);
                    remaining -= (int) Math.min(file.size(), limit);
                    cache.put(key, file);
                    if (file.size() > limit) {
                        partial = true;
                        return null;
                    }
                }
                if (file.binary() || file.content() == null || file.content().endsWith("[File truncated]")) {
                    partial = true;
                    return null;
                }
                String[] lines = file.content().replace("\r\n", "\n").split("\n", -1);
                if (element.endLine() > lines.length) {
                    partial = true;
                    return null;
                }
                return ElementEvolutionProjector.digest(String.join("\n", Arrays.copyOfRange(lines, element.startLine() - 1, element.endLine())));
            } catch (Exception ex) {
                partial = true;
                return null;
            }
        }
    }

    public Graph graph(UUID key, String head, String path, String elementId) throws Exception {
        var repo = require(key);
        var history = history(repo, head);
        if (path == null || path.isBlank() || path.startsWith("/") || Arrays.asList(path.split("/")).contains("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A safe file path is required");
        }
        var rows = jdbc.queryForList("SELECT l.*,d.type,d.description FROM code_element_links l JOIN detected_refactorings d ON d.id=l.refactoring_id JOIN refactoring_jobs j ON j.id=d.job_id WHERE l.repository_id=? AND j.status='COMPLETED' AND l.commit_sha IN (" + placeholders(history.shas().size()) + ") ORDER BY l.id LIMIT " + (MAX_LINKS + 1), arguments(repo.getId(), history.shas()));
        boolean partial = history.partial() || rows.size() > MAX_LINKS;
        if (rows.size() > MAX_LINKS) {
            rows = rows.subList(0, MAX_LINKS);
        }
        List<Edge> edges = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (var row : rows) {
            String from = (String) row.get("from_id"), to = (String) row.get("to_id"), sha = (String) row.get("commit_sha");
            ids.add(from);
            ids.add(to);
            edges.add(new Edge(row.get("id").toString(), from, to, sha, (String) row.get("relation"), (String) row.get("confidence"), (String) row.get("reason"), (String) row.get("type"), (String) row.get("description"), history.messages().getOrDefault(sha, "")));
        }
        Map<String, Node> nodes = new LinkedHashMap<>();
        if (!ids.isEmpty()) {
            for (var row : jdbc.queryForList("SELECT * FROM code_element_snapshots WHERE repository_id=? AND id IN (" + placeholders(ids.size()) + ")", arguments(repo.getId(), ids))) {
                var node = new Node((String) row.get("id"), (String) row.get("commit_sha"), (String) row.get("file_path"), (String) row.get("kind"), (String) row.get("signature"), ((Number) row.get("start_line")).intValue(), ((Number) row.get("end_line")).intValue(), ((Number) row.get("start_column")).intValue(), ((Number) row.get("end_column")).intValue(), (String) row.get("source_hash"));
                nodes.put(node.id(), node);
            }
        }
        partial = partial || nodes.values().stream().anyMatch(n -> n.sourceHash() == null);
        edges.addAll(continuity(nodes, edges, history.rank()));
        List<Node> elements = new ArrayList<>();
        Map<String, Integer> newest = new HashMap<>();
        for (var node : nodes.values()) {
            if (node.filePath().equals(path)) {
                newest.merge(node.kind() + ":" + node.signature(), history.rank().getOrDefault(node.sha(), Integer.MAX_VALUE), Math::min);
            }
        }
        for (var node : nodes.values()) {
            if (node.filePath().equals(path) && history.rank().getOrDefault(node.sha(), Integer.MAX_VALUE).equals(newest.get(node.kind() + ":" + node.signature()))) {
                elements.add(node);
            }
        }
        elements.sort(Comparator.comparing(Node::kind).thenComparing(Node::signature).thenComparingInt(Node::startLine));
        if (elements.size() > 100) {
            elements = elements.subList(0, 100);
            partial = true;
        }
        if (elementId == null || elementId.isBlank()) {
            return new Graph(head, elements, List.of(), List.of(), coverage(repo.getId(), history), partial);
        }
        if (!nodes.containsKey(elementId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Element is unavailable in this repository/history window");
        }
        Set<String> connected = new LinkedHashSet<>();
        connected.add(elementId);
        List<Edge> selected = new ArrayList<>();
        Set<String> selectedIds = new HashSet<>();
        boolean changed = true;
        while (changed && selected.size() < 100 && connected.size() < 200) {
            changed = false;
            for (var edge : edges) {
                if (!selectedIds.contains(edge.id()) && (connected.contains(edge.fromId()) || connected.contains(edge.toId()))) {
                    selected.add(edge);
                    selectedIds.add(edge.id());
                    connected.add(edge.fromId());
                    connected.add(edge.toId());
                    changed = true;
                    if (selected.size() >= 100 || connected.size() >= 200) {
                        break;
                    }
                }
            }
        }
        if (edges.stream().anyMatch(e -> !selectedIds.contains(e.id()) && (connected.contains(e.fromId()) || connected.contains(e.toId())))) {
            partial = true;
        }
        selected.sort(Comparator.<Edge>comparingInt(e -> history.rank().getOrDefault(e.commitSha(), Integer.MAX_VALUE)).reversed().thenComparing(Edge::id));
        List<Node> connectedNodes = connected.stream().map(nodes::get).filter(Objects::nonNull).toList();
        return new Graph(head, elements, connectedNodes, selected, coverage(repo.getId(), history), partial);
    }

    // connect gaps between saved refactorings
    static List<Edge> continuity(Map<String, Node> nodes, List<Edge> edges, Map<String, Integer> rank) {
        Map<String, List<Node>> after = new HashMap<>();
        Set<String> beforeIds = new HashSet<>();
        for (var edge : edges) {
            beforeIds.add(edge.fromId());
            Node node = nodes.get(edge.toId());
            if (node != null && node.sourceHash() != null) {
                after.computeIfAbsent(sourceKey(node), k -> new ArrayList<>()).add(node);
            }
        }
        List<Edge> result = new ArrayList<>();
        for (String id : beforeIds) {
            Node before = nodes.get(id);
            if (before == null || before.sourceHash() == null) {
                continue;
            }
            int position = rank.getOrDefault(before.sha(), -1), nearest = Integer.MAX_VALUE;
            Set<String> matches = new HashSet<>();
            for (Node candidate : after.getOrDefault(sourceKey(before), List.of())) {
                int candidateRank = rank.getOrDefault(candidate.sha(), -1);
                if (candidate.id().equals(before.id()) || candidateRank <= position) {
                    continue;
                }
                if (candidateRank < nearest) {
                    nearest = candidateRank;
                    matches.clear();
                }
                if (candidateRank == nearest) {
                    matches.add(candidate.id());
                }
            }
            if (matches.size() == 1) {
                String from = matches.iterator().next();
                result.add(new Edge("inferred:" + from + ":" + id, from, id, before.sha(), "CONTINUITY", "INFERRED",
                        "Same declaration, path and source at two observed revisions; intervening continuity is inferred, not detector-confirmed.", "CONTINUITY", "Matching observed source", ""));
            }
        }
        return result;
    }

    private static String sourceKey(Node node) {
        return node.kind() + "\n" + node.filePath() + "\n" + node.signature() + "\n" + node.sourceHash();
    }
}
