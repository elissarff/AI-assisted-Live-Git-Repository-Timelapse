package com.timelapse.backend.service.git;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.springframework.stereotype.Service;

@Service
public class GitRepositoryService {
    @org.springframework.beans.factory.annotation.Value("${app.limits.repository-bytes:268435456}")
    private long maxRepositoryBytes = 268435456L;
    @org.springframework.beans.factory.annotation.Value("${app.limits.min-free-bytes:2147483648}")
    private long minFreeBytes = 2147483648L;
    @org.springframework.beans.factory.annotation.Value("${app.limits.transfer-seconds:120}")
    private int transferSeconds = 120;

    private com.timelapse.backend.service.security.GitTransferBudget budget(Path directory) {
        return new com.timelapse.backend.service.security.GitTransferBudget(
                directory, maxRepositoryBytes, minFreeBytes, transferSeconds);
    }


    public boolean repositoryExists(Path gitDirectory) {
        return Files.isDirectory(gitDirectory) && Files.exists(gitDirectory.resolve("HEAD"));
    }

    public void cloneBare(String remoteUrl, Path destination) throws Exception {
        cloneBare(remoteUrl, destination, (CredentialsProvider) null);
    }

    public void cloneBare(String remoteUrl, Path destination, String username, String password) throws Exception {
        cloneBare(remoteUrl, destination, credentials(username, password));
    }

    public void cloneBare(String remoteUrl, Path destination, CredentialsProvider credentials) throws Exception {
        var budget = budget(destination);
        budget.checkAfterTransfer();
        var command = Git.cloneRepository()
                .setURI(remoteUrl)
                .setDirectory(destination.toFile())
                .setBare(true).setTimeout(transferSeconds).setProgressMonitor(budget);
        if (credentials != null) {
            command.setCredentialsProvider(credentials);
        }
        try (Git ignored = command.call()) {
            budget.checkAfterTransfer();
        } catch (org.eclipse.jgit.api.errors.GitAPIException ex) {
            budget.checkAfterTransfer();
            throw ex;
        }
    }

    public Repository openRepository(Path gitDirectory) throws Exception {
        return new FileRepositoryBuilder().setGitDir(gitDirectory.toFile()).build();
    }

    public void fetch(Path gitDirectory) throws Exception {
        fetch(gitDirectory, (CredentialsProvider) null);
    }

    public void fetch(Path gitDirectory, String username, String password) throws Exception {
        fetch(gitDirectory, credentials(username, password));
    }

    public void fetch(Path gitDirectory, CredentialsProvider credentials) throws Exception {
        var budget = com.timelapse.backend.service.security.GitTransferBudget.forFetch(
                gitDirectory, minFreeBytes, transferSeconds);
        budget.checkAfterTransfer();
        try (Repository repository = openRepository(gitDirectory); Git git = new Git(repository)) {
            // Bare clones can have a fetch configuration that only updates their original
            // refs. Explicitly track every remote branch so newly created branches
            // are discoverable after a repository sync.
            var command = git.fetch()
                    .setRemote("origin")
                    .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/origin/*"))
                    .setRemoveDeletedRefs(true).setTimeout(transferSeconds).setProgressMonitor(budget);
            if (credentials != null) {
                command.setCredentialsProvider(credentials);
            }
            try {
                command.call();
            } catch (org.eclipse.jgit.api.errors.GitAPIException ex) {
                budget.checkAfterTransfer();
                throw ex;
            }
            budget.checkAfterTransfer();
        }
    }

    public String getRemoteBranchHead(Path gitDirectory, String branch) throws Exception {
        try (Repository repository = openRepository(gitDirectory)) {
            ObjectId objectId = resolveBranch(repository, branch);
            return objectId != null ? objectId.getName() : null;
        }
    }

    public String detectDefaultBranch(Path gitDirectory) throws Exception {
        try (Repository repository = openRepository(gitDirectory)) {
            String branch = repository.getBranch();
            if (branch != null && !branch.isBlank() && !"HEAD".equals(branch)) {
                return branch;
            }
            var target = repository.exactRef("HEAD");
            if (target != null && target.isSymbolic() && target.getTarget() != null) {
                String name = target.getTarget().getName();
                if (name.startsWith("refs/heads/")) {
                    return name.substring("refs/heads/".length());
                }
            }
            return "main";
        }
    }

    public java.util.List<String> listBranches(Path gitDirectory) throws Exception {
        try (Repository repository = openRepository(gitDirectory)) {
            java.util.Set<String> names = new java.util.TreeSet<>();
            // Once remote-tracking refs exist, they are the authoritative branch
            // list. Avoid mixing in stale refs/heads left by an older bare clone.
            for (org.eclipse.jgit.lib.Ref ref : repository.getRefDatabase().getRefsByPrefix("refs/remotes/origin/")) {
                String name = ref.getName().substring("refs/remotes/origin/".length());
                if (!name.equals("HEAD")) names.add(name);
            }
            if (names.isEmpty()) {
                // Support a freshly cloned bare repository before its first fetch.
                for (org.eclipse.jgit.lib.Ref ref : repository.getRefDatabase().getRefsByPrefix("refs/heads/")) {
                    names.add(ref.getName().substring("refs/heads/".length()));
                }
            }
            return java.util.List.copyOf(names);
        }
    }

    ObjectId resolveBranch(Repository repository, String branch) throws Exception {
        if (branch == null || branch.isBlank()) {
            return null;
        }
        ObjectId objectId = repository.resolve("refs/remotes/origin/" + branch);
        if (objectId == null) {
            objectId = repository.resolve("refs/heads/" + branch);
        }
        return objectId;
    }

    private CredentialsProvider credentials(String username, String password) {
        if (username == null || password == null) {
            return null;
        }
        return new UsernamePasswordCredentialsProvider(username, password);
    }
}
