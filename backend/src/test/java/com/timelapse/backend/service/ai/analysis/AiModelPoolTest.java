package com.timelapse.backend.service.ai.analysis;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AiModelPoolTest {
    @Test
    void preservesPreferredOrderAndEachModelsExplicitBudgets() {
        var models = new AiModelPool("backup:4:225000:18,third:14:225000:480").candidates("primary", new AiRequestLimits(), 480);
        assertEquals("primary", models.get(0).model());
        assertEquals("backup", models.get(1).model());
        assertEquals(4, models.get(1).requestsPerMinute());
        assertEquals(18, models.get(1).requestsPerDay());
        assertEquals(480, models.get(2).requestsPerDay());
        assertEquals(1, new AiModelPool("").candidates("primary", new AiRequestLimits(), 480).size());
        assertEquals(1, new AiModelPool("primary:1:10000:1").candidates("primary", new AiRequestLimits(), 480).size());
    }
    @Test
    void invalidOrDuplicateRoutesFailBeforeTheAppCanCallThem() {
        for (String config : new String[]{"backup", "backup:0:1000:5", "backup:no:1000:5", "../bad:1:1000:5", "backup:1:1000:5,backup:2:1000:5"})
            assertThrows(IllegalArgumentException.class, () -> new AiModelPool(config));
    }
}
