package com.timelapse.backend.service.retrieval;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic, shared tokenization for code indexing and natural-language
 * retrieval.
 */
public final class CodeTerms {

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]{2,}");
    private static final Set<String> STOP = Set.of("the", "this", "that", "where", "which", "what", "how", "does", "did", "with", "from", "into", "for", "and", "are", "was", "were", "can", "you", "our", "code", "find", "show", "explain", "please", "through", "across", "between", "evolve", "evolution", "changed", "change", "return", "const", "let", "var", "public", "private", "static", "void", "class", "function", "import", "export", "string", "true", "false", "null");
    private static final List<Set<String>> CONCEPTS = List.of(
            Set.of("access", "permission", "authorization", "authorize", "allowed", "allow", "deny", "forbidden", "owner", "ownership", "stranger", "strangers"),
            Set.of("authentication", "authenticate", "auth", "login", "signin", "signedin", "password", "credential", "session"),
            Set.of("payment", "billing", "checkout", "charge", "invoice", "purchase"),
            Set.of("cache", "caching", "cached", "memo", "memoize"),
            Set.of("delete", "deletion", "remove", "removed", "erase"),
            Set.of("error", "exception", "failure", "failed", "retry"),
            Set.of("database", "persist", "persistence", "storage", "save", "repository"));

    public static String document(String text) {
        return text.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("([A-Z])([A-Z][a-z])", "$1 $2").replace('_', ' ').toLowerCase(Locale.ROOT);
    }

    public static List<String> words(String text) {
        var result = new LinkedHashSet<String>();
        var matcher = WORD.matcher(document(text));
        while (matcher.find() && result.size() < 32) {
            String word = matcher.group();
            if (!STOP.contains(word) && word.length() <= 64) {
                result.add(word);
            }
        }
        return List.copyOf(result);
    }

    public static List<String> expandedWords(String text) {
        var words = new LinkedHashSet<>(words(text));
        for (var group : CONCEPTS) {
            if (group.stream().anyMatch(words::contains)) {
                words.addAll(group);
            }
        }
        return words.stream().limit(64).toList();
    }

    public static String query(String text) {
        // Only tokenizer-produced alphanumerics reach PostgreSQL's tsquery parser.
        return String.join(" | ", expandedWords(text).stream().map(word -> word + ":*").toList());
    }

    private CodeTerms() {
    }
}
