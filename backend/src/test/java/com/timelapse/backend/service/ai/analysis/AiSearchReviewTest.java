package com.timelapse.backend.service.ai.analysis;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.timelapse.backend.service.retrieval.CodeRetrieval;

class AiSearchReviewTest {

    final ObjectMapper mapper = new ObjectMapper();
    List<AiSearchReview.Candidate> candidates = List.of(new AiSearchReview.Candidate("c0", "a".repeat(40), "A.ts", 50, 52, "line1\nline2\nline3", "a".repeat(40), "MODIFY", "AFTER"));

    String result(String id, String start, String end, String score) {
        return "{\"summary\":\"Evidence\",\"assessments\":[{\"id\":\"" + id + "\",\"startLine\":" + start + ",\"endLine\":" + end + ",\"relevance\":" + score + ",\"reason\":\"Source grounded reason\"}]}";
    }

    @Test
    void acceptsTheEntireScoreSpectrumWithoutFiltering() throws Exception {
        for (String score : List.of("0", "0.001", "0.25", "0.999", "1")) {
            var assessed = AiSearchReview.validate(mapper.readTree(result("c0", "50", "52", score)), candidates);
            assertEquals(1, assessed.size());
            assertEquals(Double.parseDouble(score), assessed.getFirst().relevance());
        }
    }

    @Test
    void rejectsInventedIdsOutOfWindowLinesInvalidScoresAndMissingAssessments() throws Exception {
        for (String value : List.of(result("other", "50", "52", "0.8"), result("c0", "49", "52", "0.8"), result("c0", "50", "53", "0.8"), result("c0", "51.5", "52", "0.8"), result("c0", "50", "52", "1.01"), result("c0", "50", "52", "-0.1"), "{\"summary\":\"Missing weak candidate\",\"assessments\":[]}")) {
            assertThrows(Exception.class, () -> AiSearchReview.validate(mapper.readTree(value), candidates));
        }
    }

    @Test
    void reviewWindowUsesCodeAnchorsAndNeverInventsLineNumbers() {
        String text = "// unrelated context\n".repeat(40) + "function requirePermission(user) {\n return user.owner;\n}\n" + "// more context\n".repeat(15);
        var source = new CodeRetrieval.Snippet("a".repeat(40), "Access.ts", 600, 658, text, "a".repeat(40), "MODIFY", "AFTER", "", "", 1);
        var local = new CodeRetrieval.Result("COMMIT", "a".repeat(40), "keep strangers out", List.of(source), new CodeRetrieval.Coverage(false, false, 0, 0, 1, 0, false, "ready"));
        var packet = AiSearchReview.candidates(local);
        assertEquals(1, packet.size());
        assertTrue(packet.getFirst().text().contains("requirePermission"));
        assertTrue(packet.getFirst().startLine() > 600);
        assertTrue(packet.getFirst().endLine() <= source.endLine());
    }
}
