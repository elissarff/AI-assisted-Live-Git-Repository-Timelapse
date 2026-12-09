package com.timelapse.backend.service.ai.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.timelapse.backend.service.retrieval.CodeRetrieval;
import com.timelapse.backend.service.retrieval.CodeTerms;

/**
 * AI judges only the exact source windows supplied to it; scores never act as a
 * cutoff.
 */
final class AiSearchReview {

    record Candidate(String id, String sha, String path, int startLine, int endLine, String text, String changeSha, String kind, String side) {}

    record Assessment(Candidate candidate, int startLine, int endLine, double relevance, String reason) {}

    static List<Candidate> candidates(CodeRetrieval.Result result) {
        var packet = new ArrayList<Candidate>();
        int budget = Math.min(2000, 24000 / Math.max(1, result.snippets().size()));
        var words = CodeTerms.expandedWords(result.query());
        for (int index = 0; index < result.snippets().size(); index++) {
            var source = result.snippets().get(index);
            String[] lines = source.text().split("\n", -1);
            int anchor = 0;
            for (int i = 0; i < lines.length; i++) {
                String normalized = CodeTerms.document(lines[i]);
                if (words.stream().anyMatch(normalized::contains)) {
                    anchor = i;
                    break;
                }
            }
            int start = Math.max(0, anchor - 3), end = start, used = 0;
            while (end < lines.length && used + lines[end].length() + 1 <= budget) {
                used += lines[end].length() + 1;
                end++;
            }
            if (end == start) {
                continue; // Never fabricate a reference to a truncated source line.

                        }packet.add(new Candidate("c" + index, source.sha(), source.path(), source.startLine() + start, source.startLine() + end - 1, String.join("\n", Arrays.copyOfRange(lines, start, end)), source.changeSha(), source.kind(), source.side()));
        }
        return List.copyOf(packet);
    }

    static List<Assessment> validate(JsonNode result, List<Candidate> candidates) {
        if (result == null || !result.path("summary").isTextual() || result.path("summary").asText().isBlank() || result.path("summary").asText().length() > 3000 || !result.path("assessments").isArray() || result.path("assessments").size() != candidates.size()) {
            throw invalid();
        }
        var supplied = new HashMap<String, Candidate>();
        for (var candidate : candidates) {
            supplied.put(candidate.id(), candidate);
        }
        var seen = new HashSet<String>();
        var assessed = new ArrayList<Assessment>();
        for (var value : result.path("assessments")) {
            var candidate = supplied.get(value.path("id").asText());
            if (candidate == null || !seen.add(candidate.id()) || !value.path("startLine").isIntegralNumber() || !value.path("startLine").canConvertToInt() || !value.path("endLine").isIntegralNumber() || !value.path("endLine").canConvertToInt() || !value.path("relevance").isNumber() || !value.path("reason").isTextual()) {
                throw invalid();
            }
            int start = value.path("startLine").asInt(), end = value.path("endLine").asInt();
            double score = value.path("relevance").asDouble();
            String reason = value.path("reason").asText();
            if (start < candidate.startLine() || end > candidate.endLine() || end < start || !Double.isFinite(score) || score < 0 || score > 1 || reason.isBlank() || reason.length() > 600) {
                throw invalid();
            }
            assessed.add(new Assessment(candidate, start, end, score, reason));
        }
        assessed.sort(Comparator.comparingDouble(Assessment::relevance).reversed());
        return assessed;
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("AI returned an unsupported code assessment. Please retry the search.");
    }

    private AiSearchReview() {
    }
}
