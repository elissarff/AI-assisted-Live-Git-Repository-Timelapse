package com.timelapse.backend.service.ai.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Ordered, explicitly configured free-model budgets from the project's
 * dashboard.
 */
@Component
public class AiModelPool {

    public record Budget(String model, int requestsPerMinute, int inputTokensPerMinute, int requestsPerDay) {}
    private final List<Budget> fallbacks;

    public AiModelPool(@Value("${app.ai.gemini.fallback-models:}") String specification) {
        var parsed = new ArrayList<Budget>();
        var seen = new HashSet<String>();
        if (specification != null && !specification.isBlank()) {
            for (String entry : specification.split(",", -1)) {
                String[] fields = entry.strip().split(":", -1);
                if (fields.length != 4 || !fields[0].matches("[a-zA-Z0-9][a-zA-Z0-9._-]*")) {
                    throw new IllegalArgumentException("Invalid AI fallback entry; use model:rpm:input-tpm:rpd");
                }
                try {
                    var budget = new Budget(fields[0], Integer.parseInt(fields[1]), Integer.parseInt(fields[2]), Integer.parseInt(fields[3]));
                    if (budget.requestsPerMinute() <= 0 || budget.inputTokensPerMinute() <= 0 || budget.requestsPerDay() <= 0 || !seen.add(budget.model())) {
                        throw new IllegalArgumentException("AI fallback budgets must be positive and models unique");
                    }
                    parsed.add(budget);
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Invalid numeric AI fallback budget", ex);
                }
            }
        }
        if (parsed.size() > 7) {
            throw new IllegalArgumentException("At most seven AI fallback models are supported");
        }
        fallbacks = List.copyOf(parsed);
    }

    public List<Budget> candidates(String preferred, AiRequestLimits limits, int dailyLimit) {
        var result = new ArrayList<Budget>();
        result.add(new Budget(preferred, limits.getRequestsPerMinute(), limits.getInputTokensPerMinute(), dailyLimit));
        for (var budget : fallbacks) {
            if (!budget.model().equals(preferred)) {
                result.add(budget);
            }
        }
        return List.copyOf(result);
    }
}
