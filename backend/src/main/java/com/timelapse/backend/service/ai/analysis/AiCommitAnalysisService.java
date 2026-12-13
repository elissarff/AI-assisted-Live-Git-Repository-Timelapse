package com.timelapse.backend.service.ai.analysis;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;

@Service
public class AiCommitAnalysisService {

    private final JdbcTemplate jdbc;
    private final RepositoryJpaRepository repositories;
    private final LlmProvider provider;
    private final ObjectMapper mapper;
    private final ExplicitAiService explicit;
    private final AiConsentService consent;
    private static final String PROMPT = "commit-v1";
    private static final String SCHEMA = "1";

    public AiCommitAnalysisService(JdbcTemplate jdbc, RepositoryJpaRepository repositories,
            LlmProvider provider, ObjectMapper mapper, ExplicitAiService explicit, AiConsentService consent) {
        this.jdbc = jdbc;
        this.repositories = repositories;
        this.provider = provider;
        this.mapper = mapper;
        this.explicit = explicit;
        this.consent = consent;
    }

    private RepositoryEntity repo(String key) {
        try {
            return repositories.findByRepoKey(UUID.fromString(key))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository not found"));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid repository key");
        }
    }

    public void enqueueFromSync(Long repoId, List<String> shas) {
        // Sync and playback never generate AI work.
    }

    public Map<String, Object> request(String repoKey, String sha, boolean retry) {
        return explicit.explain(UUID.fromString(repoKey), "COMMIT", sha, null);
    }

    public Map<String, Object> status(String repoKey, String sha) {
        var r = repo(repoKey);
        consent.requireAllowed(r);
        if (sha == null || !sha.matches("[a-fA-F0-9]{40}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SHA");
        }
        var rows = jdbc.queryForList("SELECT j.status,j.error,a.result::text AS result,a.category FROM ai_analysis_jobs j JOIN ai_analysis_profiles p ON p.id=j.profile_id LEFT JOIN ai_analyses a ON a.id=j.analysis_id WHERE j.repository_id=? AND j.target_type='COMMIT' AND j.target_key=? AND p.provider=? AND p.model=? AND p.prompt_version=? AND p.schema_version=? ORDER BY j.id DESC LIMIT 1",
                r.getId(), sha, provider.provider(), provider.model(), PROMPT, SCHEMA);
        if (rows.isEmpty()) {
            return Map.of("status", "NOT_REQUESTED");
        }
        var row = rows.get(0);
        if (row.get("result") != null) {
            try {
                return Map.of("status", row.get("status"), "analysis", mapper.readValue((String) row.get("result"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                }));
            } catch (Exception ex) {
                throw new IllegalStateException("Stored AI result is invalid", ex);
            }
        }
        return Map.of("status", row.get("status"), "error", row.get("error") == null ? "" : row.get("error"));
    }

}
