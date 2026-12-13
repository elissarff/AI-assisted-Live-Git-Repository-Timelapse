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

    @Test void reportsSpecificCancellationCauses() throws Exception {
        Files.write(directory.resolve("pack"), new byte[20]);
        var oversized = assertThrows(ResponseStatusException.class,
                () -> new GitTransferBudget(directory, 10, 0, 30).checkAfterTransfer());
        assertEquals(413, oversized.getStatusCode().value());
        assertTrue(oversized.getReason().contains("initial import size"));
        var disk = assertThrows(ResponseStatusException.class,
                () -> GitTransferBudget.forFetch(directory, Long.MAX_VALUE, 30).checkAfterTransfer());
        assertEquals(507, disk.getStatusCode().value());
        var timeout = assertThrows(ResponseStatusException.class,
                () -> GitTransferBudget.forFetch(directory, 0, 0).checkAfterTransfer());
        assertEquals(504, timeout.getStatusCode().value());
        var filesystem = assertThrows(ResponseStatusException.class,
                () -> GitTransferBudget.forFetch(directory.resolve("missing/repo"), 0, 30).checkAfterTransfer());
        assertEquals(500, filesystem.getStatusCode().value());
        assertNotNull(filesystem.getCause());
    }

    @Test void neverSendsAppCredentialsToAnotherHost() {
        var limits = new RepositoryLimits(new ObjectMapper(), 1, 1024, 2);
        assertThrows(IllegalArgumentException.class,
                () -> limits.checkRemoteSize("https://example.com/owner/repo.git", "secret"));
    }

    @Test void disappearingGitLockFilesDoNotFailTheSizeCheck() throws Exception {
        Files.write(directory.resolve("pack"), new byte[20]);
        var running = new java.util.concurrent.atomic.AtomicBoolean(true);
        var writer = java.util.concurrent.Executors.newSingleThreadExecutor();
        var task = writer.submit(() -> {
            while (running.get()) try {
                Files.write(directory.resolve("gc.log.lock"), new byte[1]);
                Files.deleteIfExists(directory.resolve("gc.log.lock"));
            } catch (java.io.IOException ignored) { }
        });
        try {
            var budget = new GitTransferBudget(directory, 1000, 0, 30);
            for (int i=0; i<100; i++) assertDoesNotThrow(budget::checkAfterTransfer);
        } finally { running.set(false); task.get(5,java.util.concurrent.TimeUnit.SECONDS); writer.shutdownNow(); }
    }
}
