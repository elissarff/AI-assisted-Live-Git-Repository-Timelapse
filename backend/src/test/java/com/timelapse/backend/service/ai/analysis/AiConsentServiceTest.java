package com.timelapse.backend.service.ai.analysis;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.types.RepositoryVisibility;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiConsentServiceTest {
    final UUID key = UUID.randomUUID();
    final RepositoryEntity repo = mock(RepositoryEntity.class);
    final RepositoryJpaRepository repositories = mock(RepositoryJpaRepository.class);
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final LlmProvider provider = mock(LlmProvider.class);
    final AiConsentService consent = new AiConsentService(repositories, jdbc, provider);

    @BeforeEach void setup() {
        when(repo.getId()).thenReturn(1L);
        when(repo.getVisibility()).thenReturn(RepositoryVisibility.PRIVATE);
        when(repositories.findByRepoKey(key)).thenReturn(Optional.of(repo));
        when(repositories.findById(1L)).thenReturn(Optional.of(repo));
        when(provider.provider()).thenReturn("gemini");
    }
    void enabled(boolean value) {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(1L), eq("gemini"), eq(AiConsentService.NOTICE_VERSION))).thenReturn(value);
    }
    @Test void privateReposDefaultToDisabledAndBothEntryAndProviderBoundaryRejectThem() {
        enabled(false);
        assertFalse(consent.status(key).allowed());
        assertTrue(consent.status(key).required());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> consent.requireAllowed(repo)).getStatusCode());
        assertThrows(ResponseStatusException.class, () -> consent.requireAllowed(1L));
        verify(provider, never()).model();
    }
    @Test void publicReposNeverNeedConsentAndCannotBeDisabledThroughThisSetting() {
        when(repo.getVisibility()).thenReturn(RepositoryVisibility.PUBLIC);
        assertFalse(consent.status(key).required());
        assertTrue(consent.status(key).allowed());
        consent.requireAllowed(1L);
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> consent.update(key, new AiConsentService.Update(false, AiConsentService.NOTICE_VERSION))).getStatusCode());
        verifyNoInteractions(jdbc);
    }
    @Test void enablingNeedsTheCurrentNoticeAndAnExplicitChoice() {
        assertThrows(ResponseStatusException.class, () -> consent.update(key, new AiConsentService.Update(true, "old-notice")));
        assertThrows(ResponseStatusException.class, () -> consent.update(key, new AiConsentService.Update(null, AiConsentService.NOTICE_VERSION)));
        assertThrows(ResponseStatusException.class, () -> consent.update(key, null));
        verifyNoInteractions(jdbc);
    }
    @Test void consentIsSavedForTheRepositoryAndRevocationBlocksTheNextCheck() {
        enabled(true);
        assertTrue(consent.update(key, new AiConsentService.Update(true, AiConsentService.NOTICE_VERSION)).allowed());
        verify(jdbc).update(contains("INSERT INTO ai_repository_consent"), eq(1L), eq("gemini"), eq(AiConsentService.NOTICE_VERSION), eq(true), eq(true));
        consent.requireAllowed(1L);
        enabled(false);
        assertFalse(consent.update(key, new AiConsentService.Update(false, null)).allowed());
        assertThrows(ResponseStatusException.class, () -> consent.requireAllowed(1L));
    }
    @Test void unknownVisibilityAndUnknownProvidersFailClosed() {
        when(repo.getVisibility()).thenReturn(null);
        assertFalse(consent.status(key).allowed());
        assertThrows(ResponseStatusException.class, () -> consent.requireAllowed(repo));
        when(repo.getVisibility()).thenReturn(RepositoryVisibility.PRIVATE);
        when(provider.provider()).thenReturn("other-provider");
        assertThrows(ResponseStatusException.class, () -> consent.update(key, new AiConsentService.Update(true, AiConsentService.NOTICE_VERSION)));
    }
}
