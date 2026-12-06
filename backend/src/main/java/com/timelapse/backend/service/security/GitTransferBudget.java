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
                long total = 0;
                try (var paths = Files.walk(directory)) {
                    var iterator = paths.filter(Files::isRegularFile).iterator();
                    while (iterator.hasNext()) {
                        total += Files.size(iterator.next());
                        if (total > maxBytes) return cancelled = true;
                    }
                }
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
