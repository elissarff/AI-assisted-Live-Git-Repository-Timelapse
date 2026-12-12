package com.timelapse.backend.service.ai.analysis;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.types.RepositoryVisibility;

/**
 * Repository-level consent, independent of users, IP addresses and browser
 * sessions.
 */
@Service
public class AiConsentService {

    public static final String NOTICE_VERSION = "private-code-sharing-v1";
    private final RepositoryJpaRepository repositories;
    private final JdbcTemplate jdbc;
    private final LlmProvider provider;

    public record Status(boolean required, boolean allowed, String provider, String noticeVersion) {}

    public record Update(Boolean allowed, String noticeVersion) {}

    public AiConsentService(RepositoryJpaRepository repositories, JdbcTemplate jdbc, LlmProvider provider) {
        this.repositories = repositories;
        this.jdbc = jdbc;
        this.provider = provider;
    }

    private RepositoryEntity repository(UUID key) {
        return repositories.findByRepoKey(key).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository not found"));
    }

    private boolean allowed(RepositoryEntity repo) {
        // Visibility must be known. A missing/unknown visibility never authorizes sharing.
        if (repo.getVisibility() == RepositoryVisibility.PUBLIC) {
            return true;
        }
        if (repo.getVisibility() != RepositoryVisibility.PRIVATE) {
            return false;
        }
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM ai_repository_consent WHERE repository_id=? AND provider=? AND notice_version=? AND enabled=TRUE)",
                Boolean.class, repo.getId(), provider.provider(), NOTICE_VERSION));
    }

    public Status status(UUID key) {
        var repo = repository(key);
        return new Status(repo.getVisibility() != RepositoryVisibility.PUBLIC, allowed(repo), provider.provider(), NOTICE_VERSION);
    }

    public Status update(UUID key, Update update) {
        var repo = repository(key);
        if (repo.getVisibility() != RepositoryVisibility.PRIVATE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "AI consent settings apply only to private repositories");
        }
        if (update == null || update.allowed() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "allowed is required");
        }
        if (update.allowed() && (!NOTICE_VERSION.equals(update.noticeVersion()) || !"gemini".equals(provider.provider()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Reload the current AI sharing notice before enabling AI");
        }
        jdbc.update("INSERT INTO ai_repository_consent(repository_id,provider,notice_version,enabled,accepted_at,updated_at) VALUES (?,?,?,?,CASE WHEN ? THEN now() ELSE NULL END,now()) ON CONFLICT(repository_id) DO UPDATE SET provider=excluded.provider,notice_version=excluded.notice_version,enabled=excluded.enabled,accepted_at=CASE WHEN excluded.enabled THEN now() ELSE ai_repository_consent.accepted_at END,updated_at=now()",
                repo.getId(), provider.provider(), NOTICE_VERSION, update.allowed(), update.allowed());
        return status(key);
    }

    public void requireAllowed(RepositoryEntity repo) {
        if (!allowed(repo)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "AI is disabled for this private repository. Review and accept the AI data-sharing notice to enable it.");
        }
    }

    /**
     * Re-read consent immediately before every provider call, including
     * fallback attempts.
     */
    public void requireAllowed(long repositoryId) {
        requireAllowed(repositories.findById(repositoryId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository not found")));
    }
}
