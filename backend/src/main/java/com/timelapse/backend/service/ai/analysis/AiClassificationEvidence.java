package com.timelapse.backend.service.ai.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.timelapse.backend.dto.CommitDetailDto;
import com.timelapse.backend.dto.FileChangeDto;
import com.timelapse.backend.types.DiffLineType;

/**
 * Compact, distributed evidence rather than spending the budget on the first
 * patch.
 */
final class AiClassificationEvidence {

    static final int MAX_COMMITS = 24;
    static final int MAX_BATCH_BYTES = 48000;
    static final int MAX_COMMIT_BYTES = 2400;
    static final int OUTPUT_TOKENS = 8192;

    static String build(CommitDetailDto commit) {
        List<FileChangeDto> files = new ArrayList<>(commit.files() == null ? List.of() : commit.files());
        files.sort(Comparator.comparingInt(AiClassificationEvidence::priority).thenComparing(AiClassificationEvidence::path));
        var text = new StringBuilder("Message: " + AiRepositoryContext.utf8Bounded(commit.message() == null ? "" : commit.message(), 500)
                + "\nTotals: " + commit.filesChanged() + " files; +" + commit.additions() + " -" + commit.deletions()
                + "\nEvidence is sampled: metadata for up to 12 files; changed-line excerpts for up to 6 files. Omitted code is unknown.\n");
        var metadata = new StringBuilder();
        for (var file : files.stream().limit(12).toList()) {
            metadata.append(file.changeType()).append(' ').append(path(file));
            if (file.oldPath() != null && !file.oldPath().equals(file.newPath())) {
                metadata.append(" (was ").append(file.oldPath()).append(')');
            }
            metadata.append(" +").append(file.additions()).append(" -").append(file.deletions());
            if (file.binary()) {
                metadata.append(" [binary]");
            }
            metadata.append('\n');
        }
        text.append(AiRepositoryContext.utf8Bounded(metadata.toString(), 900));
        for (var file : files.stream().filter(f -> !f.binary()).limit(6).toList()) {
            var changes = new StringBuilder();
            int added = 0, removed = 0;
            if (file.hunks() == null) {
                continue;
            }
            for (var hunk : file.hunks()) {
                if (hunk.lines() == null) {
                    continue;
                }
                for (var line : hunk.lines()) {
                    if (line.type() == DiffLineType.ADDITION && added < 2) {
                        changes.append('+').append(line.newLineNumber()).append(": ").append(AiRepositoryContext.utf8Bounded(line.content(), 65)).append('\n');
                        added++;
                    } else if (line.type() == DiffLineType.DELETION && removed < 2) {
                        changes.append('-').append(line.oldLineNumber()).append(": ").append(AiRepositoryContext.utf8Bounded(line.content(), 65)).append('\n');
                        removed++;
                    }
                    if (added == 2 && removed == 2) {
                        break;
                    }
                }
                if (added == 2 && removed == 2) {
                    break;
                }
            }
            if (!changes.isEmpty()) {
                text.append("Sample ").append(path(file)).append(":\n")
                        .append(AiRepositoryContext.utf8Bounded(changes.toString(), 260));
            }
        }
        return AiRepositoryContext.utf8Bounded(text.toString(), MAX_COMMIT_BYTES);
    }

    private static String path(FileChangeDto file) {
        return file.newPath() == null || "/dev/null".equals(file.newPath()) ? String.valueOf(file.oldPath()) : file.newPath();
    }

    private static int priority(FileChangeDto file) {
        String path = path(file).toLowerCase(Locale.ROOT);
        if (path.contains("/generated/") || path.contains("/dist/") || path.endsWith(".lock")
                || path.endsWith("lock.json") || path.endsWith(".min.js") || file.binary()) {
            return 3;
        }
        if (path.contains("test") || path.contains("spec")) {
            return 1;
        }
        return 0;
    }
}
