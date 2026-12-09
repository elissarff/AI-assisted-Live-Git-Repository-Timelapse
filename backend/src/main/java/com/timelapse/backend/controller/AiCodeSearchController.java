package com.timelapse.backend.controller;

import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.timelapse.backend.service.ai.analysis.AiCodeSearch;
import com.timelapse.backend.service.retrieval.CodeRetrieval;

@RestController
@RequestMapping("/api/repositories/{repoKey}/ai/search")
public class AiCodeSearchController {

    private final AiCodeSearch service;

    public AiCodeSearchController(AiCodeSearch service) {
        this.service = service;
    }

    public record Request(String sha, String query, String scope, String head, String from, String to, String fromSha, String toSha, String action, Boolean retryIndex) {}

    @PostMapping
    public Map<String, Object> search(@PathVariable UUID repoKey, @RequestBody Request request) throws Exception {
        var range = "HISTORY".equals(request.scope()) ? new CodeRetrieval.Range(request.head(), request.from(), request.to(), request.fromSha(), request.toSha()) : null;
        return service.search(repoKey, request.sha(), request.query(), request.scope(), range, request.action(), Boolean.TRUE.equals(request.retryIndex()));
    }
}
