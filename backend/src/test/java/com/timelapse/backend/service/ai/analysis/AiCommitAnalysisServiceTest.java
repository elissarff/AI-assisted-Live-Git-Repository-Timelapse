package com.timelapse.backend.service.ai.analysis;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiCommitAnalysisServiceTest {
    @Test
    void legacyManualRequestsUseTheSameExplicitAdmissionPath() {
        var explicit = mock(ExplicitAiService.class);
        var provider = mock(LlmProvider.class);
        var service = new AiCommitAnalysisService(mock(JdbcTemplate.class), mock(RepositoryJpaRepository.class),
                provider, new ObjectMapper(), explicit, mock(AiConsentService.class));
        UUID key = UUID.randomUUID();
        String sha = "a".repeat(40);
        var expected = Map.<String, Object>of("status", "COMPLETED", "analysis", Map.of("summary", "Saved"));
        when(explicit.explain(key, "COMMIT", sha, null)).thenReturn(expected);
        assertSame(expected, service.request(key.toString(), sha, true));
        verifyNoInteractions(provider);
    }

    @Test
    void legacySavedStatusRemainsReadableWithoutGeneration() throws Exception {
        UUID key = UUID.randomUUID();
        String sha = "a".repeat(40);
        var repo = mock(RepositoryEntity.class);
        when(repo.getId()).thenReturn(1L);
        var repositories = mock(RepositoryJpaRepository.class);
        when(repositories.findByRepoKey(key)).thenReturn(Optional.of(repo));
        var jdbc = mock(JdbcTemplate.class);
        var provider = mock(LlmProvider.class);
        when(provider.provider()).thenReturn("gemini");
        when(provider.model()).thenReturn("test");
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(java.util.List.of(
                Map.of("status", "COMPLETED", "result", "{\"summary\":\"Saved\"}")));
        var explicit = mock(ExplicitAiService.class);
        var service = new AiCommitAnalysisService(jdbc, repositories, provider, new ObjectMapper(), explicit, mock(AiConsentService.class));
        assertEquals("COMPLETED", service.status(key.toString(), sha).get("status"));
        assertThrows(ResponseStatusException.class, () -> service.status(key.toString(), "bad"));
        verifyNoInteractions(explicit);
    }
}
