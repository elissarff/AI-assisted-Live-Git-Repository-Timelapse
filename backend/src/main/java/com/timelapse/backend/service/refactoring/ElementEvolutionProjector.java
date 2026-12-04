package com.timelapse.backend.service.refactoring;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Interpret detector-declared elements; statements/invocations are never
 * element identities.
 */
@Component
public class ElementEvolutionProjector {

    public record Element(String kind, String signature, String filePath, int startLine, int endLine, int startColumn, int endColumn) {}

    public record Link(Element before, Element after, String relation, String confidence, String reason) {}

    private record Candidate(Element element, String description, boolean typed) {}
    private static final Set<String> METHODS = Set.of("RENAME_METHOD", "MOVE_OPERATION", "MOVE_AND_RENAME_OPERATION", "MOVE_RENAME_OPERATION", "PULL_UP_OPERATION", "PUSH_DOWN_OPERATION");
    private static final Set<String> CLASSES = Set.of("RENAME_CLASS", "MOVE_CLASS", "MOVE_RENAME_CLASS", "MOVE_AND_RENAME_CLASS");
    private static final Set<String> METHOD_CHANGES = Set.of("ADD_METHOD_ANNOTATION", "REMOVE_METHOD_ANNOTATION", "MODIFY_METHOD_ANNOTATION",
            "CHANGE_OPERATION_ACCESS_MODIFIER", "CHANGE_METHOD_ACCESS_MODIFIER", "CHANGE_RETURN_TYPE", "ADD_PARAMETER", "REMOVE_PARAMETER",
            "REORDER_PARAMETER", "RENAME_PARAMETER", "CHANGE_PARAMETER_TYPE", "ADD_THROWN_EXCEPTION_TYPE", "REMOVE_THROWN_EXCEPTION_TYPE",
            "CHANGE_THROWN_EXCEPTION_TYPE", "ADD_METHOD_MODIFIER", "REMOVE_METHOD_MODIFIER");
    private static final Set<String> CLASS_CHANGES = Set.of("ADD_CLASS_ANNOTATION", "REMOVE_CLASS_ANNOTATION", "MODIFY_CLASS_ANNOTATION",
            "CHANGE_CLASS_ACCESS_MODIFIER", "ADD_CLASS_MODIFIER", "REMOVE_CLASS_MODIFIER");
    private static final Set<String> EXTRACTIONS = Set.of("EXTRACT_OPERATION", "EXTRACT_AND_MOVE_OPERATION", "EXTRACT_CLASS", "EXTRACT_SUPERCLASS", "EXTRACT_INTERFACE");

    public List<Link> project(String type, JsonNode before, JsonNode after) {
        boolean extraction = EXTRACTIONS.contains(type);
        if (!extraction && !METHODS.contains(type) && !CLASSES.contains(type) && !METHOD_CHANGES.contains(type) && !CLASS_CHANGES.contains(type)) {
            return List.of();
        }
        String kind = CLASSES.contains(type) || CLASS_CHANGES.contains(type) || type.contains("CLASS") || type.contains("INTERFACE") ? "CLASS" : "METHOD";
        List<Candidate> left = candidates(before, kind), right = candidates(after, kind);
        if (left.isEmpty() || right.isEmpty()) {
            return List.of();
        }
        List<Link> result = new ArrayList<>();
        if (extraction) {
            List<Candidate> sources = left.stream().filter(c -> c.description().contains("declaration") && !c.description().startsWith("extracted code")).toList();
            List<Candidate> extracted = right.stream().filter(c -> c.description().startsWith("extracted ") && !c.description().contains("code ") && !c.description().contains("invocation")).toList();
            if (sources.size() == 1 && extracted.size() == 1) {
                add(result, sources.get(0), extracted.get(0), "EXTRACT", true);
                var continued = right.stream().filter(c -> c.description().contains("source ") && c.description().contains("after extraction")).toList();
                if (continued.size() == 1) {
                    add(result, sources.get(0), continued.get(0), "CONTINUE", true);
                }
            }
        } else if (left.size() == 1 && right.size() == 1) {
            add(result, left.get(0), right.get(0), METHOD_CHANGES.contains(type) || CLASS_CHANGES.contains(type) ? "CHANGE" : type.contains("MOVE") && type.contains("RENAME") ? "MOVE_RENAME" : type.contains("MOVE") || type.contains("PULL") || type.contains("PUSH") ? "MOVE" : "RENAME", true);
        } else {
            // Multiple declarations are not paired by source order or a Cartesian product.
            for (Candidate source : left) {
                var matches = right.stream().filter(c -> c.element().signature().equals(source.element().signature())).toList();
                long sourceCount = left.stream().filter(c -> c.element().signature().equals(source.element().signature())).count();
                if (matches.size() == 1 && sourceCount == 1) {
                    add(result, source, matches.get(0), "CANDIDATE", false);
                }
            }
        }
        return List.copyOf(result);
    }

    private static void add(List<Link> links, Candidate from, Candidate to, String relation, boolean direct) {
        boolean confirmed = direct && from.typed() && to.typed();
        links.add(new Link(from.element(), to.element(), relation, confirmed ? "CONFIRMED" : "INFERRED",
                confirmed ? "Explicit declaration correspondence in RefactoringMiner's detected refactoring; not a formal correctness proof."
                        : "Declaration pairing inferred from incomplete or ambiguous detector locations; inspect both revisions."));
    }

    // filter locations down to declarations. avoid method calls.
    private static List<Candidate> candidates(JsonNode locations, String kind) {
        Map<Element, Candidate> unique = new LinkedHashMap<>();
        if (locations == null || !locations.isArray()) {
            return List.of();
        }
        for (var location : locations) {
            String type = location.path("codeElementType").asText("").toUpperCase(Locale.ROOT);
            String description = location.path("description").asText("").toLowerCase(Locale.ROOT);
            boolean typed = kind.equals("METHOD") ? type.equals("METHOD_DECLARATION") || type.equals("CONSTRUCTOR_DECLARATION")
                    : Set.of("TYPE_DECLARATION", "CLASS_DECLARATION", "INTERFACE_DECLARATION", "ENUM_DECLARATION", "RECORD_DECLARATION", "ANNOTATION_TYPE_DECLARATION").contains(type);
            boolean legacy = type.isEmpty() && description.contains(kind.equals("METHOD") ? "method declaration" : "type declaration")
                    && !description.contains("invocation") && !description.startsWith("extracted code");
            if (!typed && !legacy) {
                continue;
            }
            String path = location.path("filePath").asText("");
            String signature = location.path("codeElement").asText("").strip().replaceAll("\\s+", " ");
            int start = location.path("startLine").asInt(0), end = location.path("endLine").asInt(start);
            if (path.isBlank() || path.startsWith("/") || Arrays.asList(path.split("/")).contains("..") || signature.isBlank() || start < 1 || end < start) {
                continue;
            }
            var element = new Element(kind, signature, path, start, end, location.path("startColumn").asInt(0), location.path("endColumn").asInt(0));
            unique.putIfAbsent(element, new Candidate(element, description, typed));
        }
        return List.copyOf(unique.values());
    }

    public static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String identity(long repo, String sha, Element element) {
        return digest(repo + "\n" + sha + "\n" + element.kind() + "\n" + element.filePath() + "\n" + element.signature()
                + "\n" + element.startLine() + ":" + element.endLine() + ":" + element.startColumn() + ":" + element.endColumn());
    }
}
