package com.timelapse.backend.service.security;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.eclipse.jgit.lib.ProgressMonitor;

/** Cancellation checks also bound fetches and repositories that grow after preflight. */
public final class GitTransferBudget implements ProgressMonitor {
    private final Path directory;
    private final long maxBytes, minFreeBytes, deadline;
    private long nextCheck;
    private boolean cancelled;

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
        if (cancelled) return true;
        long now = System.nanoTime();
        if (now >= deadline) return cancelled = true;
        if (now < nextCheck) return false;
        nextCheck = now + TimeUnit.MILLISECONDS.toNanos(500);
        try {
            Path existing = Files.exists(directory) ? directory : directory.getParent();
            if (Files.getFileStore(existing).getUsableSpace() < minFreeBytes) return cancelled = true;
            if (Files.exists(directory)) {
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
                if (total[0] > maxBytes) return cancelled = true;
            }
        } catch (java.io.IOException ex) { return cancelled = true; }
        return false;
    }

    public void checkAfterTransfer() {
        nextCheck = 0;
        if (isCancelled()) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE,
                "Git transfer stopped: repository size, free disk space, or transfer time limit reached");
    }
}
