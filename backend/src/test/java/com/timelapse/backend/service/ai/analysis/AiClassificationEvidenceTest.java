package com.timelapse.backend.service.ai.analysis;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.timelapse.backend.dto.*;
import com.timelapse.backend.types.*;
import static org.junit.jupiter.api.Assertions.*;

class AiClassificationEvidenceTest {
    @Test
    void samplesSourceAndTestsBeforeDependencyNoiseAndIncludesBothSidesOfChange() {
        var lock = file("package-lock.json", "NOISY_LOCKFILE".repeat(500));
        var source = file("src/OrderService.java", "validateOrder()");
        var test = file("tests/OrderServiceTest.java", "rejectInvalidOrder()");
        var detail = new CommitDetailDto("a".repeat(40), "aaaaaaa", "Validate orders", null, null, List.of(), 3, 30, 15, List.of(lock, source, test));
        String evidence = AiClassificationEvidence.build(detail);
        assertTrue(evidence.contains("Totals: 3 files; +30 -15"));
        assertTrue(evidence.indexOf("src/OrderService.java") < evidence.indexOf("package-lock.json"));
        assertTrue(evidence.contains("tests/OrderServiceTest.java"));
        assertTrue(evidence.contains("+2: validateOrder()"));
        assertTrue(evidence.contains("-1: previousBehavior()"));
        assertFalse(evidence.contains("CONTEXT_NOISE"));
        assertTrue(evidence.getBytes(StandardCharsets.UTF_8).length <= AiClassificationEvidence.MAX_COMMIT_BYTES);
        assertTrue(evidence.contains("Evidence is sampled"));
    }

    static FileChangeDto file(String path, String addition) {
        return new FileChangeDto(path, path, FileChangeType.MODIFY, 10, 5, false, List.of(
                new DiffHunkDto(1, 3, 1, 3, List.of(
                        new DiffLineDto(DiffLineType.CONTEXT, 1, 1, "CONTEXT_NOISE".repeat(100)),
                        new DiffLineDto(DiffLineType.DELETION, 1, null, "previousBehavior()"),
                        new DiffLineDto(DiffLineType.ADDITION, null, 2, addition)))));
    }
}
