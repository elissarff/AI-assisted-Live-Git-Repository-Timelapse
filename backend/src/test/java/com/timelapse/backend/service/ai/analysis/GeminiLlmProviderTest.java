package com.timelapse.backend.service.ai.analysis;

import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GeminiLlmProviderTest {
    final ObjectMapper mapper = new ObjectMapper();
    final GeminiLlmProvider provider = new GeminiLlmProvider(mapper, "test-key", "test-model");

    @Test
    void categoryAndExplanationRequestsHaveTheirOwnSchemasAndOutputBudgets() {
        var category = mapper.valueToTree(provider.requestBody("Classify", "Evidence", 8192, AiResponseSchemas.CLASSIFICATION));
        var explanation = mapper.valueToTree(provider.requestBody("Explain", "Evidence", 2400));
        assertEquals(8192, category.path("generationConfig").path("maxOutputTokens").asInt());
        assertEquals(2400, explanation.path("generationConfig").path("maxOutputTokens").asInt());
        var categorySchema = category.path("generationConfig").path("responseJsonSchema");
        var explanationSchema = explanation.path("generationConfig").path("responseJsonSchema");
        assertEquals("array", categorySchema.path("properties").path("commits").path("type").asText());
        assertEquals("string", categorySchema.path("properties").path("commits").path("items").path("properties").path("sha").path("type").asText());
        assertEquals("string", explanationSchema.path("properties").path("summary").path("type").asText());
        assertEquals(6, explanationSchema.path("required").size());
        assertEquals(9, explanationSchema.path("properties").path("category").path("enum").size());
        assertFalse(explanationSchema.path("additionalProperties").asBoolean());
        assertTrue(category.path("contents").get(0).path("parts").get(0).path("text").asText().contains("untrusted data"));
        assertThrows(IllegalArgumentException.class, () -> provider.requestBody("", "", 0));
    }

    private String response(String finish, List<Map<String, Object>> parts) throws Exception {
        return mapper.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", finish,
                "content", Map.of("parts", parts)))));
    }
    private String response(String text) throws Exception {
        return response("STOP", List.of(Map.of("text", text)));
    }

    @Test
    void joinsAllAnswerPartsAndIgnoresThoughtAndNonTextParts() throws Exception {
        String body = response("STOP", List.of(
                Map.of("thought", true, "text", "java: private reasoning is not JSON"),
                Map.of("text", "{\"summary\":\"Explains "),
                Map.of("functionCall", Map.of("name", "ignored")),
                Map.of("text", "the code\"}")));
        assertEquals("Explains the code", provider.parseResponse(body).path("summary").asText());
    }

    @Test
    void acceptsOneCompleteOuterJsonFenceWithoutChangingCodeInsideStrings() throws Exception {
        String summary = "Uses Java:\n```java\nreturn \"value\";\n```";
        String json = mapper.writeValueAsString(Map.of("summary", summary));
        assertEquals(summary, provider.parseResponse(response("```json\n" + json + "\n```")).path("summary").asText());
        assertEquals(summary, provider.parseResponse(response(json)).path("summary").asText());
    }

    @Test
    void malformedJavaTokenProducesSafeRetryMessageInsteadOfJacksonInternals() throws Exception {
        String malformed = "{\n\"summary\":\"Explains the file\",\n\"purpose\": java\n}";
        var error = assertThrows(IllegalStateException.class, () -> provider.parseResponse(response(malformed)));
        assertEquals(GeminiLlmProvider.INVALID_RESPONSE, error.getMessage());
        assertEquals(GeminiLlmProvider.INVALID_RESPONSE, AiRequestAdmission.publicMessage(error));
        assertFalse(error.getMessage().contains("Unrecognized token"));
        assertFalse(error.getMessage().contains("StreamReadFeature"));
    }

    @Test
    void rejectsTruncationEvenIfThePartialResponseLooksLikeValidJson() throws Exception {
        var error = assertThrows(IllegalStateException.class,
                () -> provider.parseResponse(response("MAX_TOKENS", List.of(Map.of("text", "{}")))));
        assertEquals("AI response was cut short. Please try again.", error.getMessage());
    }

    @Test
    void rejectsTrailingTextExtraObjectsEmptyAnswersAndWrongRootTypes() throws Exception {
        for (String text : List.of("{} java", "{} {}", "", "[]", "null", "\"java\"", "```java\nclass App {}\n```")) {
            var error = assertThrows(IllegalStateException.class, () -> provider.parseResponse(response(text)));
            assertEquals(GeminiLlmProvider.INVALID_RESPONSE, error.getMessage());
        }
        assertThrows(IllegalStateException.class, () -> provider.parseResponse("{\"candidates\":[]}"));
        assertThrows(IllegalStateException.class, () -> provider.parseResponse(response("STOP", List.of(Map.of("thought", true, "text", "thought only")))));
    }

    @Test
    void blockedResponsesAndBrokenEnvelopesAreNotParsedAsAnswers() throws Exception {
        assertThrows(IllegalStateException.class, () -> provider.parseResponse(response("SAFETY", List.of(Map.of("text", "{}")))));
        var error = assertThrows(IllegalStateException.class, () -> provider.parseResponse("<html>upstream error</html>"));
        assertEquals(GeminiLlmProvider.INVALID_RESPONSE, error.getMessage());
    }
    @Test
    void quotaFeedbackDistinguishesDailyExhaustionAndRespectsRetryHints() {
        var daily = provider.quotaFailure("{\"error\":{\"details\":[{\"violations\":[{\"quotaId\":\"GenerateRequestsPerDayPerProjectPerModel-FreeTier\"}]}]}}", "");
        assertTrue(daily.daily());
        var minute = provider.quotaFailure("{\"error\":{\"details\":[{\"retryDelay\":\"12.5s\"}]}}", "10");
        assertFalse(minute.daily());
        assertEquals(13500, minute.retryAfterMillis());
        assertEquals(60000, provider.quotaFailure("not-json", "").retryAfterMillis());
        assertTrue(provider.quotaFailure("{\"error\":{\"message\":\"Requests per day exceeded\"}}", "").daily());
    }

    @SuppressWarnings("unchecked")
    @Test
    void httpRequestUsesTheSelectedModelAndRemainingDeadlineWithoutChangingDefault() throws Exception {
        var client = org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        var response = org.mockito.Mockito.mock(java.net.http.HttpResponse.class);
        org.mockito.Mockito.when(response.statusCode()).thenReturn(200);
        org.mockito.Mockito.when(response.body()).thenReturn(response("{\"summary\":\"Routed\"}"));
        org.mockito.Mockito.when(client.send(org.mockito.ArgumentMatchers.any(java.net.http.HttpRequest.class),
                org.mockito.ArgumentMatchers.any(java.net.http.HttpResponse.BodyHandler.class))).thenReturn(response);
        var routed = new GeminiLlmProvider(mapper, "test-key", "primary", client);
        assertEquals("Routed", routed.analyzeModelWithin("backup", "Explain", "Evidence", 2400,
                AiResponseSchemas.EXPLANATION, java.time.Duration.ofSeconds(8)).path("summary").asText());
        var captured = org.mockito.ArgumentCaptor.forClass(java.net.http.HttpRequest.class);
        org.mockito.Mockito.verify(client).send(captured.capture(), org.mockito.ArgumentMatchers.any());
        assertTrue(captured.getValue().uri().toString().endsWith("/models/backup:generateContent"));
        assertEquals(java.time.Duration.ofSeconds(8), captured.getValue().timeout().orElseThrow());
        assertEquals("primary", routed.model());
    }

    @Test
    void temporaryServerFailuresAreTypedForFallbackButClientFailuresAreNot() throws Exception {
        var client = org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        @SuppressWarnings("unchecked")
        var response = (java.net.http.HttpResponse<String>) org.mockito.Mockito.mock(java.net.http.HttpResponse.class);
        org.mockito.Mockito.when(client.send(org.mockito.ArgumentMatchers.any(java.net.http.HttpRequest.class),
                org.mockito.ArgumentMatchers.<java.net.http.HttpResponse.BodyHandler<String>>any())).thenReturn(response);
        var service = new GeminiLlmProvider(mapper, "test-key", "test-model", client);
        for (int status : List.of(500, 502, 503, 504)) {
            org.mockito.Mockito.when(response.statusCode()).thenReturn(status);
            assertThrows(GeminiUnavailableException.class, () -> service.analyze("instructions", "evidence"));
        }
        org.mockito.Mockito.when(response.statusCode()).thenReturn(403);
        org.mockito.Mockito.when(response.body()).thenReturn("{}");
        var error = assertThrows(IllegalStateException.class, () -> service.analyze("instructions", "evidence"));
        assertFalse(error instanceof GeminiUnavailableException);
    }
}
