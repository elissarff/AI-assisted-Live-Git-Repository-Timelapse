package com.timelapse.backend.service.ai.analysis;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.service.retrieval.CodeRetrieval;
import com.timelapse.backend.types.RepositoryVisibility;

class AiCodeSearchTest {

    static final String SHA = "a".repeat(40);

    static class Fixture {

        final CodeRetrieval retrieval = mock(CodeRetrieval.class);
        final AiRequestAdmission admission = mock(AiRequestAdmission.class);
        final LlmProvider provider = mock(LlmProvider.class);
        final RepositoryEntity repo = mock(RepositoryEntity.class);
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        final ObjectMapper mapper = new ObjectMapper();
        final UUID key = UUID.randomUUID();
        final AiCodeSearch service = new AiCodeSearch(retrieval, admission, provider, jdbc, mapper, new AiConsentService(mock(com.timelapse.backend.repository.RepositoryJpaRepository.class), jdbc, provider));

        Fixture() throws Exception {
            when(repo.getId()).thenReturn(1L);
            when(repo.getVisibility()).thenReturn(RepositoryVisibility.PUBLIC);
            when(retrieval.require(key)).thenReturn(repo);
            when(provider.provider()).thenReturn("test");
            when(provider.model()).thenReturn("model");
            when(admission.generate(anyLong(), anyString(), anyString(), eq(600), anyMap())).thenReturn(new AiGenerationResult(mapper.readTree("{\"terms\":[\"login\",\"signup\",\"sessions\"]}"), "model"));
            when(admission.execute(anyLong(), anyString(), eq("EXPLAIN"), any())).thenAnswer(i -> ((Callable<?>) i.getArgument(3)).call());
        }

        void results(boolean building, CodeRetrieval.Snippet... snippets) throws Exception {
            when(retrieval.search(eq(repo), eq(SHA), anyString(), isNull(), eq(false))).thenReturn(new CodeRetrieval.Result("COMMIT", SHA, "access", List.of(snippets), new CodeRetrieval.Coverage(building, false, 0, 0, snippets.length, 0, building, building ? "building" : "ready")));
        }

        Map<String, Object> run(String action) throws Exception {
            return service.search(key, SHA, "access", "COMMIT", null, action, false);
        }

        void output(String text) throws Exception {
            when(admission.generate(anyLong(), anyString(), anyString(), eq(3600), anyMap())).thenReturn(new AiGenerationResult(mapper.readTree(text), "model"));
        }
    }

    static CodeRetrieval.Snippet source(String path) {
        return new CodeRetrieval.Snippet(SHA, path, 50, 52, "function permitted() {\n return false;\n}", SHA, "SNAPSHOT", "AFTER", "", "", 1);
    }

    @Test
    void progressIsLocalButSearchInterpretsTheQuestionBeforeWaitingForCode() throws Exception {
        var f = new Fixture();
        f.results(true);
        assertEquals(true, f.run("SEARCH").get("indexing"));
        verifyNoInteractions(f.admission);
        assertEquals(true, f.run("JUDGE").get("reviewPending"));
        verify(f.admission, times(1)).generate(anyLong(), anyString(), eq("access"), eq(600), anyMap());
        verify(f.admission, never()).generate(anyLong(), anyString(), anyString(), eq(3600), anyMap());
    }

    @Test
    void failedAiSearchDoesNotExposeUnreviewedCandidates() throws Exception {
        var f = new Fixture();
        f.results(false, source("Access.ts"));
        when(f.admission.generate(anyLong(), anyString(), anyString(), anyInt(), anyMap())).thenThrow(new IllegalStateException("Daily AI allowance used"));
        var result = f.run("JUDGE");
        assertEquals("COMPLETED", result.get("status"));
        assertEquals("LOCAL", result.get("method"));
        assertEquals(0, ((List<?>) result.get("hits")).size());
        assertTrue(result.containsKey("aiError"));
        verify(f.admission, times(1)).generate(anyLong(), anyString(), anyString(), anyInt(), anyMap());
    }

    @Test
    void interpretationAndReviewAreCachedAndLowScoresRemainVisible() throws Exception {
        var f = new Fixture();
        f.results(false, source("Weak.ts"), source("Important.ts"));
        var saved = new HashMap<String, String>();
        when(f.jdbc.queryForList(anyString(), anyLong(), anyString(), anyString())).thenAnswer(i -> saved.containsKey(i.getArgument(2)) ? List.of(Map.of("result", saved.get(i.getArgument(2)))) : List.of());
        when(f.jdbc.update(anyString(), any(Object[].class))).thenAnswer(i -> {
            saved.put(i.getArgument(2), i.getArgument(5));
            return 1;
        });
        f.output("{\"summary\":\"Important checks access.\",\"assessments\":[{\"id\":\"c0\",\"startLine\":50,\"endLine\":50,\"relevance\":0.02,\"reason\":\"Weak context\"},{\"id\":\"c1\",\"startLine\":51,\"endLine\":51,\"relevance\":0.94,\"reason\":\"Denies access\"}]}");
        var result = f.run(null);
        assertEquals("AI_REVIEWED", result.get("method"));
        var hits = (List<?>) result.get("hits");
        assertEquals(2, hits.size());
        assertEquals("Important.ts", ((Map<?, ?>) hits.getFirst()).get("path"));
        assertEquals(51, ((Map<?, ?>) hits.getFirst()).get("startLine"));
        assertEquals(0.02, ((Map<?, ?>) hits.getLast()).get("relevance"));
        f.run("JUDGE");
        verify(f.admission, times(1)).generate(anyLong(), anyString(), anyString(), eq(600), anyMap());
        verify(f.admission, times(1)).generate(eq(1L), contains("Read the supplied code"), argThat(text -> text.contains("return false") && text.contains("Important.ts") && text.contains(SHA)), eq(3600), anyMap());
    }

    @Test
    void invalidAiReferencesAreNotCachedAndNeverBecomeHighlights() throws Exception {
        var f = new Fixture();
        f.results(false, source("Access.ts"));
        f.output("{\"summary\":\"Access\",\"assessments\":[{\"id\":\"c0\",\"startLine\":1,\"endLine\":51,\"relevance\":0.9,\"reason\":\"Invented range\"}]}");
        var result = f.run("JUDGE");
        assertNotEquals("AI_REVIEWED", result.get("method"));
        assertEquals(0, ((List<?>) result.get("hits")).size());
        assertTrue(result.containsKey("aiError"));
        verify(f.jdbc, times(1)).update(anyString(), any(Object[].class)); // Only valid interpretation is cached.
    }

    @Test
    void authenticationExpandsThroughAiBeforeRetrieval() throws Exception {
        var f = new Fixture();
        f.results(false);
        var response = f.service.search(f.key, SHA, "authentication", "COMMIT", null, "JUDGE", false);
        assertEquals(true, response.get("meaningReady"));
        verify(f.retrieval).search(eq(f.repo), eq(SHA), argThat(query -> query.contains("login") && query.contains("signup") && query.contains("sessions")), isNull(), eq(false));
        verify(f.admission, times(1)).generate(anyLong(), contains("Interpret the user's"), eq("authentication"), eq(600), anyMap());
    }

    @Test
    void requestSupportsClientsOmittingOptionalFields() throws Exception {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var request = mapper.readValue("{\"sha\":\"" + SHA + "\",\"query\":\"access\"}", com.timelapse.backend.controller.AiCodeSearchController.Request.class);
        assertNull(request.retryIndex());
        assertNull(request.action());
    }
    @Test
    void privateSearchRequiresConsentButLocalIndexProgressDoesNotCallAi() throws Exception {
        var f = new Fixture();
        when(f.repo.getVisibility()).thenReturn(RepositoryVisibility.PRIVATE);
        f.results(false, source("Access.ts"));
        f.run("SEARCH");
        verifyNoInteractions(f.admission);
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> f.run("JUDGE"));
        verifyNoInteractions(f.admission);
        when(f.jdbc.queryForObject(contains("ai_repository_consent"), eq(Boolean.class), eq(1L), eq("test"), eq(AiConsentService.NOTICE_VERSION))).thenReturn(true);
        f.run("JUDGE");
        verify(f.admission).generate(anyLong(), anyString(), anyString(), eq(600), anyMap());
    }
}
