package com.timelapse.backend.service.ai.analysis;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Provider-neutral contract; results are validated before persistence.
 */
public interface LlmProvider {

    JsonNode explain(String evidence) throws Exception;

    default JsonNode analyze(String instructions, String evidence) throws Exception {
        return explain(instructions + "\n" + evidence);
    }

    default JsonNode analyze(String instructions, String evidence, int maxOutputTokens) throws Exception {
        return analyze(instructions, evidence);
    }

    default JsonNode analyzeStructured(String instructions, String evidence, int maxOutputTokens,
            java.util.Map<String, Object> responseSchema) throws Exception {
        return analyze(instructions, evidence, maxOutputTokens);
    }

    default JsonNode analyzeModel(String selectedModel, String instructions, String evidence, int maxOutputTokens,
            java.util.Map<String, Object> responseSchema) throws Exception {
        if (!model().equals(selectedModel)) {
            throw new IllegalArgumentException("Provider does not support this model route");
        }
        return analyzeStructured(instructions, evidence, maxOutputTokens, responseSchema);
    }

    default JsonNode analyzeModelWithin(String selectedModel, String instructions, String evidence, int maxOutputTokens,
            java.util.Map<String, Object> responseSchema, java.time.Duration timeout) throws Exception {
        return analyzeModel(selectedModel, instructions, evidence, maxOutputTokens, responseSchema);
    }

    String provider();

    String model();
}
