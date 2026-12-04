package com.timelapse.backend.service.ai.analysis;

import java.util.List;
import java.util.Map;

/**
 * Provider output shapes; application validation still checks lengths and exact
 * commit IDs.
 */
final class AiResponseSchemas {

    private static final Map<String, Object> TEXT = Map.of("type", "string");
    private static final Map<String, Object> CATEGORY = Map.of("type", "string", "enum", ExplicitAiService.CATEGORIES.stream().sorted().toList());
    private static final Map<String, Object> STRINGS = Map.of("type", "array", "items", TEXT);
    static final Map<String, Object> EXPLANATION = object(Map.of(
            "summary", prose("Short factual summary"),
            "purpose", prose("Likely purpose; disclose uncertainty"),
            "significance", prose("Concise impact supported by evidence"),
            "category", CATEGORY,
            "affectedComponents", STRINGS,
            "tags", STRINGS), List.of("summary", "purpose", "significance", "category", "affectedComponents", "tags"));
    static final Map<String, Object> CLASSIFICATION = object(Map.of("commits", Map.of("type", "array", "items", object(Map.of(
            "sha", TEXT,
            "summary", prose("Factual commit summary, at most 300 characters"),
            "category", CATEGORY,
            "tags", STRINGS), List.of("sha", "summary", "category", "tags")))), List.of("commits"));

    private static Map<String, Object> prose(String description) {
        return Map.of("type", "string", "description", description + ". Use concise text, not code blocks.");
    }

    private static Map<String, Object> object(Map<String, Object> properties, List<String> required) {
        return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
    }

    private AiResponseSchemas() {
    }
}
