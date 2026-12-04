package com.timelapse.backend.service.ai.analysis;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Component;

import com.timelapse.backend.service.git.GitRepositoryService;

/**
 * Local lexical retrieval. Matches are evidence candidates, not a resolved call
 * graph.
 */
@Component
public class AiRepositoryContext {

    static final int MAX_TREE_ENTRIES = 4000;
    static final int MAX_READ_FILES = 80;
    static final int MAX_FILE_BYTES = 16000;
    static final int MAX_CONTEXT_BYTES = 12000;
    private static final Set<String> SKIP = Set.of("node_modules", "vendor", "dist", "build", "target", ".git", ".next", ".venv", "venv", "coverage", "__pycache__", "generated");
    private static final Set<String> EXTENSIONS = Set.of("java", "kt", "kts", "ts", "tsx", "js", "jsx", "mjs", "cjs", "py", "cs", "go", "rs", "rb", "php", "vue", "svelte");
    private static final Set<String> COMMON = Set.of("if", "for", "while", "switch", "catch", "return", "function", "class", "interface", "public", "private", "protected", "static", "void", "String", "string", "const", "let", "var", "null", "true", "false", "import", "from", "export", "default", "async", "await", "new", "this", "self", "def", "int", "boolean", "Object", "get", "set", "main");
    private static final Pattern WORD = Pattern.compile("[A-Za-z_$][\\w$]{2,}");
    private static final Pattern IMPORT = Pattern.compile("(?m)(?:\\b(?:import|export)\\s+(?:[^;\\n]*?\\s+from\\s+)?|\\b(?:require|import)\\s*\\(\\s*)[\"']([^\"']+)[\"']");
    private static final Pattern JAVA_IMPORT = Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([\\w.]+)(?:\\.\\*)?\\s*;");
    private static final Pattern PYTHON_IMPORT = Pattern.compile("(?m)^\\s*(?:from\\s+([.\\w]+)\\s+import|import\\s+([\\w.]+))");
    private static final Pattern DECLARATION = Pattern.compile("\\b(?:class|interface|record|enum|function|def|struct|trait|type)\\s+(\\w+)|\\b(?:export\\s+)?(?:const|let)\\s+(\\w+)\\s*=");
    private final GitRepositoryService repositories;
    // Immutable blobs can be reused across commits. Bound the process cache to 256 file reads of at most 16000 bytes each.
    private final Map<String, Source> blobs = Collections.synchronizedMap(new LinkedHashMap<>(256, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Source> entry) {
            return size() > 256;
        }
    });

    public AiRepositoryContext(GitRepositoryService repositories) {
        this.repositories = repositories;
    }

    public String evidence(Path directory, String sha, String selectedPath) throws Exception {
        try (var repository = repositories.openRepository(directory); var revisions = new RevWalk(repository)) {
            var commit = revisions.parseCommit(ObjectId.fromString(sha));
            Source selected;
            try (var target = TreeWalk.forPath(repository, selectedPath, commit.getTree())) {
                if (target == null || !regular(target.getFileMode(0))) {
                    return "\nRepository context at " + sha + ": selected file is absent or not a regular file; no relationships retrieved.\n";
                }
                selected = read(repository, directory, target.getObjectId(0));
            }
            if (selected.binary()) {
                return "\nRepository context unavailable for a binary file.\n";
            }
            List<Blob> paths = new ArrayList<>();
            int visited = 0;
            boolean treePartial = false;
            try (var tree = new TreeWalk(repository)) {
                tree.addTree(commit.getTree());
                while (tree.next()) {
                    if (++visited > MAX_TREE_ENTRIES) {
                        treePartial = true;
                        break;
                    }
                    String path = tree.getPathString();
                    if (tree.isSubtree()) {
                        if (!SKIP.contains(tree.getNameString())) {
                            tree.enterSubtree();
                        }
                    } else if (regular(tree.getFileMode(0)) && sourcePath(path) && !path.equals(selectedPath)) {
                        paths.add(new Blob(path, tree.getObjectId(0).copy()));
                    }
                }
            }
            Set<String> selectedWords = words(selected.text());
            Set<String> symbols = declarations(selected.text());
            symbols.add(stem(selectedPath));
            Set<String> imports = imports(selectedPath, selected.text(), paths);
            List<Blob> candidates = new ArrayList<>(paths);
            candidates.sort(Comparator.<Blob>comparingInt(b -> initialScore(b.path(), selectedPath, imports, selectedWords)).reversed().thenComparing(Blob::path));
            List<Match> matches = new ArrayList<>();
            int scanned = 0;
            boolean partialReads = selected.truncated();
            for (var blob : candidates) {
                if (scanned >= MAX_READ_FILES) {
                    break;
                }
                scanned++;
                Source source = read(repository, directory, blob.id());
                partialReads |= source.truncated();
                if (source.binary()) {
                    continue;
                }
                Set<String> candidateWords = words(source.text());
                boolean reference = symbols.stream().anyMatch(candidateWords::contains);
                boolean direct = imports.contains(blob.path());
                boolean definition = selectedWords.contains(stem(blob.path())) && declarations(source.text()).contains(stem(blob.path()));
                boolean test = testFor(blob.path(), selectedPath);
                if (!direct && !definition && !reference && !test) {
                    continue;
                }
                int score = initialScore(blob.path(), selectedPath, imports, selectedWords) + (reference ? 25 : 0);
                String reason = direct ? "resolved import path" : definition ? "referenced type name / definition candidate"
                        : test ? "test filename match" : "symbol reference candidate";
                Set<String> anchors = direct || definition ? selectedWords : symbols;
                matches.add(new Match(blob.path(), reason, source, score, anchors));
            }
            matches.sort(Comparator.comparingInt(Match::score).reversed().thenComparing(Match::path));
            // Keep distinct evidence types: dependencies, references, and tests can all be useful.
            List<Match> chosen = new ArrayList<>();
            for (String reason : List.of("resolved import path", "referenced type name / definition candidate", "symbol reference candidate", "test filename match")) {
                matches.stream().filter(m -> m.reason().equals(reason)).findFirst().ifPresent(m -> {
                    if (!chosen.contains(m)) {
                        chosen.add(m);

                    }
                });
            }
            for (var match : matches) {
                if (chosen.size() < 6 && !chosen.contains(match)) {
                    chosen.add(match);
                }
            }
            chosen.sort(Comparator.comparingInt(Match::score).reversed().thenComparing(Match::path));
            var text = new StringBuilder("\nRepository relationship evidence — revision " + sha + ":\n"
                    + "Local import resolution and lexical matches only; candidates do not prove a call or runtime behavior.\n"
                    + "Scanned " + scanned + " source files; supplied " + chosen.size() + " related snippets. "
                    + "Limits: 4000 tree entries, 80 source reads, 16000 bytes/read, 6 snippets, 12000 context bytes.\n"
                    + "Coverage is partial; external dependencies and dynamic references may be unresolved. "
                    + "Tree limit reached: " + treePartial + "; source read limits reached: " + (partialReads || candidates.size() > scanned) + ".\n");
            for (var match : chosen) {
                text.append("\nSource: ").append(match.path()).append(" @ ").append(sha).append("\nReason: ").append(match.reason()).append("\n")
                        .append(excerpt(match.source().text(), match.anchors(), 1500));
                if (match.source().truncated()) {
                    text.append("[Source read truncated]\n");
                }
            }
            if (chosen.isEmpty()) {
                text.append("No related code found within the search bounds.\n");
            }
            return utf8Bounded(text.toString(), MAX_CONTEXT_BYTES);
        }
    }

    private Source read(Repository repository, Path directory, ObjectId id) throws Exception {
        String key = directory.toAbsolutePath().normalize() + ":" + id.name();
        Source cached = blobs.get(key);
        if (cached != null) {
            return cached;
        }
        var loader = repository.open(id);
        byte[] data;
        try (var stream = loader.openStream()) {
            data = stream.readNBytes(MAX_FILE_BYTES);
        }
        boolean binary = false;
        for (byte value : data) {
            if (value == 0) {
                binary = true;
                break;
            }
        }
        var result = new Source(binary ? "" : new String(data, StandardCharsets.UTF_8), loader.getSize() > data.length, binary);
        blobs.put(key, result);
        return result;
    }

    private static boolean regular(FileMode mode) {
        return FileMode.REGULAR_FILE.equals(mode) || FileMode.EXECUTABLE_FILE.equals(mode);
    }

    private static boolean sourcePath(String path) {
        int dot = path.lastIndexOf('.');
        return dot >= 0 && EXTENSIONS.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT))
                && !path.endsWith(".min.js") && !path.endsWith(".d.ts") && !path.contains("/generated/");
    }

    private static String stem(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.indexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash + 1);
    }

    private static boolean testFor(String path, String selected) {
        String lower = path.toLowerCase(Locale.ROOT);
        return (lower.contains("test") || lower.contains("spec"))
                && stem(path).toLowerCase(Locale.ROOT).contains(stem(selected).toLowerCase(Locale.ROOT));
    }

    private static int initialScore(String path, String selected, Set<String> imports, Set<String> selectedWords) {
        return (imports.contains(path) ? 200 : 0) + (testFor(path, selected) ? 140 : 0)
                + (selectedWords.contains(stem(path)) ? 100 : 0) + (parent(path).equals(parent(selected)) ? 30 : 0);
    }

    private static Set<String> words(String text) {
        Set<String> result = new LinkedHashSet<>();
        var matcher = WORD.matcher(text);
        while (matcher.find()) {
            if (!COMMON.contains(matcher.group())) {
                result.add(matcher.group());
            }
        }
        return result;
    }

    private static Set<String> declarations(String text) {
        Set<String> result = new LinkedHashSet<>();
        var matcher = DECLARATION.matcher(text);
        while (matcher.find() && result.size() < 20) {
            result.add(matcher.group(1) == null ? matcher.group(2) : matcher.group(1));
        }
        return result;
    }

    private static Set<String> imports(String selected, String text, List<Blob> paths) {
        Set<String> modules = new LinkedHashSet<>();
        var js = IMPORT.matcher(text);
        while (js.find() && modules.size() < 40) {
            String module = js.group(1);
            if (module.startsWith(".")) {
                modules.add(Path.of(parent(selected)).resolve(module).normalize().toString().replace('\\', '/'));
            }
        }
        var java = JAVA_IMPORT.matcher(text);
        while (java.find() && modules.size() < 40) {
            modules.add(java.group(1).replace('.', '/'));
        }
        var python = PYTHON_IMPORT.matcher(text);
        while (python.find() && modules.size() < 40) {
            String module = python.group(1) == null ? python.group(2) : python.group(1);
            int dots = 0;
            while (dots < module.length() && module.charAt(dots) == '.') {
                dots++;
            }
            String prefix = "";
            if (dots > 0) {
                Path directory = Path.of(parent(selected));
                for (int i = 1; i < dots; i++) {
                    directory = directory.resolve("..");
                }
                prefix = directory.normalize().toString().replace('\\', '/');
                if (!prefix.isEmpty()) {
                    prefix += "/";
                }
            }
            modules.add(prefix + module.substring(dots).replace('.', '/'));
        }
        Set<String> variants = new HashSet<>();
        for (String module : modules) {
            if (module.startsWith("../") || module.startsWith("/")) {
                continue;
            }
            variants.add(module);
            variants.add(module + "/__init__.py");
            for (String ext : EXTENSIONS) {
                variants.add(module + "." + ext);
                variants.add(module + "/index." + ext);
            }
        }
        Set<String> result = new HashSet<>();
        for (var blob : paths) {
            String suffix = blob.path();
            while (!suffix.isEmpty()) {
                if (variants.contains(suffix)) {
                    result.add(blob.path());
                    break;
                }
                int slash = suffix.indexOf('/');
                if (slash < 0) {
                    break;
                }
                suffix = suffix.substring(slash + 1);
            }
        }
        return result;
    }

    static String excerpt(String content, Set<String> anchors, int maxBytes) {
        String[] lines = content.split("\\R", -1);
        List<Integer> matches = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            Set<String> lineWords = words(lines[i]);
            if (lineWords.stream().anyMatch(anchors::contains)) {
                matches.add(i);
            }
        }
        // Definitions and invocations precede import-only matches when choosing windows.
        matches.sort(Comparator.<Integer>comparingInt(i -> lines[i].contains("(") || DECLARATION.matcher(lines[i]).find() ? 0 : 1).thenComparingInt(i -> i));
        SortedSet<Integer> included = new TreeSet<>();
        for (int anchor : matches.stream().limit(3).toList()) {
            for (int i = Math.max(0, anchor - 2); i <= Math.min(lines.length - 1, anchor + 3); i++) {
                included.add(i);
            }
        }
        if (included.isEmpty()) {
            for (int i = 0; i < Math.min(12, lines.length); i++) {
                included.add(i);
            }
        }
        StringBuilder result = new StringBuilder();
        int previous = -1;
        for (int i : included) {
            if (previous >= 0 && i > previous + 1) {
                result.append("...\n");
            }
            result.append("L").append(i + 1).append(": ").append(lines[i]).append('\n');
            previous = i;
        }
        return utf8Bounded(result.toString(), maxBytes);
    }

    static String utf8Bounded(String value, int maxBytes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        String suffix = "\n[Evidence truncated]\n";
        if (maxBytes < 0) {
            throw new IllegalArgumentException("Negative evidence budget");
        }
        if (maxBytes <= suffix.length()) {
            return suffix.substring(0, maxBytes);
        }
        int end = maxBytes - suffix.length();
        while (end > 0 && (bytes[end] & 0xc0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8) + suffix;
    }

    private record Blob(String path, ObjectId id) {}

    private record Source(String text, boolean truncated, boolean binary) {}

    private record Match(String path, String reason, Source source, int score, Set<String> anchors) {}
}
