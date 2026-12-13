package com.timelapse.backend.service.security;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Cancellation checks also bound fetches and repositories that grow after preflight. */
public final class GitTransferBudget implements ProgressMonitor {
    private final Path directory;
    private final long maxBytes, minFreeBytes, deadline;
    private long nextCheck;
    private ResponseStatusException failure;

    /** Incremental fetches are bounded by disk reserve and time, not initial import size. */
    public static GitTransferBudget forFetch(Path directory, long minFreeBytes, int seconds) {
        return new GitTransferBudget(directory, 0, minFreeBytes, seconds);
    }

    public GitTransferBudget(Path directory, long maxBytes, long minFreeBytes, int seconds) {
        this.directory = directory;
        this.maxBytes = maxBytes;
        this.minFreeBytes = minFreeBytes;
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    }

    @Override public void start(int totalTasks) { }
    @Override public void beginTask(String title, int totalWork) { }
    @Override public void update(int completed) { isCancelled(); }
    @Override public void endTask() { }
    @Override public void showDuration(boolean enabled) { }
    @Override public boolean isCancelled() {
        if (failure != null) return true;
        long now = System.nanoTime();
        if (now >= deadline) return cancel(HttpStatus.GATEWAY_TIMEOUT, "Git transfer exceeded its configured time limit");
        if (now < nextCheck) return false;
        nextCheck = now + TimeUnit.MILLISECONDS.toNanos(500);
        try {
            Path existing = Files.exists(directory) ? directory : directory.getParent();
            if (Files.getFileStore(existing).getUsableSpace() < minFreeBytes)
                return cancel(HttpStatus.INSUFFICIENT_STORAGE, "Git transfer stopped: available disk space is below the configured reserve");
            if (maxBytes > 0 && Files.exists(directory)) {
                long[] total = {0};
                Files.walkFileTree(directory, new java.nio.file.SimpleFileVisitor<Path>() {
                    @Override public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attributes) {
                        if (attributes.isRegularFile()) total[0] += attributes.size();
                        return total[0] > maxBytes ? java.nio.file.FileVisitResult.TERMINATE : java.nio.file.FileVisitResult.CONTINUE;
                    }
                    @Override public java.nio.file.FileVisitResult visitFileFailed(Path file, java.io.IOException error) throws java.io.IOException {
                        // Git creates/removes lock and GC files while a fetch completes.
                        if (error instanceof java.nio.file.NoSuchFileException) return java.nio.file.FileVisitResult.CONTINUE;
                        throw error;
                    }
                });
                if (total[0] > maxBytes)
                    return cancel(HttpStatus.PAYLOAD_TOO_LARGE, "Repository exceeds the configured initial import size limit");
            }
        } catch (java.io.IOException ex) {
            failure = new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Unable to check Git transfer filesystem limits", ex);
            return true;
        }
        return false;
    }

    private boolean cancel(HttpStatus status, String reason) {
        failure = new ResponseStatusException(status, reason);
        return true;
    }

    public void checkAfterTransfer() {
        nextCheck = 0;
        if (isCancelled()) throw failure;
    }
}
