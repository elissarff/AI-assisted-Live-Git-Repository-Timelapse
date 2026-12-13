package com.timelapse.backend.service.git;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jgit.api.Git;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class GitRepositoryFetchTest {

    @TempDir
    Path directory;

    @Test
    void fetchesNewCommitsAndNoChangesWhenCloneExceedsImportCap() throws Exception {
        Path origin = directory.resolve("origin");
        Path clone = directory.resolve("clone.git");
        var service = new GitRepositoryService();
        ReflectionTestUtils.setField(service, "minFreeBytes", 0L);
        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            commit(git, origin, "first");
            service.cloneBare(origin.toUri().toString(), clone);
            // The existing clone exceeds this import cap; polling must still work.
            ReflectionTestUtils.setField(service, "maxRepositoryBytes", 1L);
            var next = commit(git, origin, "second");
            service.fetch(clone);
            assertEquals(next, service.getRemoteBranchHead(clone, "main"));
            service.fetch(clone);
            assertEquals(next, service.getRemoteBranchHead(clone, "main"));
        }
    }

    private String commit(Git git, Path origin, String content) throws Exception {
        Files.writeString(origin.resolve("file.txt"), content);
        git.add().addFilepattern("file.txt").call();
        return git.commit().setMessage(content).setAuthor("Test", "test@example.com")
                .setCommitter("Test", "test@example.com").call().name();
    }
}
