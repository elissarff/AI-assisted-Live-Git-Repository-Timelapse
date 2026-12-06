package com.timelapse.backend.service.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.web.server.ResponseStatusException;

class ResourceLimitsTest {
    @TempDir Path directory;

    @Test void rejectsExcessWorkAndReleasesCapacity() {
        var limits = new RepositoryLimits(new ObjectMapper(), 1, 1024, 2);
        limits.checkRegistration(1);
        assertThrows(ResponseStatusException.class, () -> limits.checkRegistration(2));
        limits.acquireSync();
        assertThrows(ResponseStatusException.class, limits::acquireSync);
        limits.releaseSync();
        assertDoesNotThrow(limits::acquireSync);
    }

    @Test void cancelsAnOversizedTransfer() throws Exception {
        Files.write(directory.resolve("pack"), new byte[20]);
        var budget = new GitTransferBudget(directory, 10, 0, 30);
        assertTrue(budget.isCancelled());
        assertThrows(ResponseStatusException.class, budget::checkAfterTransfer);
    }

    @Test void cancelsBeforeDiskReserveIsExhausted() {
        assertTrue(new GitTransferBudget(directory, 100, Long.MAX_VALUE, 30).isCancelled());
        assertFalse(new GitTransferBudget(directory, 100, 0, 30).isCancelled());
    }

    @Test void neverSendsAppCredentialsToAnotherHost() {
        var limits = new RepositoryLimits(new ObjectMapper(), 1, 1024, 2);
        assertThrows(IllegalArgumentException.class,
                () -> limits.checkRemoteSize("https://example.com/owner/repo.git", "secret"));
    }
}
