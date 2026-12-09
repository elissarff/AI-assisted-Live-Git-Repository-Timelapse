package com.timelapse.backend.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.timelapse.backend.dto.CommitDto;
import com.timelapse.backend.entity.GitHubInstallationEntity;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.git.GitMiningService;
import com.timelapse.backend.service.git.GitRepositoryService;
import com.timelapse.backend.service.github.GitHubTokenService;
import com.timelapse.backend.service.refactoring.RefactoringAnalysisService;
import com.timelapse.backend.service.ai.analysis.AiCommitAnalysisService;
import com.timelapse.backend.types.MonitoringType;

class RepositorySyncServiceTest {
    @Test
    void unchangedShaDoesNotProcessCommits() throws Exception {
        Fixture f = fixture(MonitoringType.POLLING, "abc");
        when(f.git.repositoryExists(any())).thenReturn(true);
        when(f.git.getRemoteBranchHead(any(), eq("main"))).thenReturn("abc");

        var result = f.service.sync(1L);

        assertFalse(result.changed());
        assertEquals(0, result.commitsProcessed());
        verify(f.gitMining, never()).getCommitsForSync(any(), any(), any());
        verify(f.token, never()).getInstallationToken(anyLong());
    }

    @Test
    void updatesLastProcessedShaWhenNewCommitsExist() throws Exception {
        Fixture f = fixture(MonitoringType.POLLING, "old");
        when(f.git.repositoryExists(any())).thenReturn(true);
        when(f.git.getRemoteBranchHead(any(), eq("main"))).thenReturn("new");
        when(f.gitMining.getCommitsForSync(any(), eq("old"), eq("new")))
                .thenReturn(List.of(new CommitDto("new", "message", "author", Instant.now())));

        var result = f.service.sync(1L);

        assertTrue(result.changed());
        assertEquals("new", f.entity.getLastProcessedSha());
        assertEquals(1, result.commitsProcessed());
        verify(f.refactoring).enqueueFromSync(1L, List.of("new"));
    }

    @Test
    void githubAppRepositoryRequestsInstallationToken() throws Exception {
        Fixture f = fixture(MonitoringType.GITHUB_APP, "same");
        GitHubInstallationEntity installation = new GitHubInstallationEntity();
        installation.setGithubInstallationId(987L);
        f.entity.setInstallation(installation);
        when(f.token.getInstallationToken(987L)).thenReturn("temporary-token");
        when(f.git.repositoryExists(any())).thenReturn(true);
        when(f.git.getRemoteBranchHead(any(), eq("main"))).thenReturn("same");

        f.service.sync(1L);

        verify(f.token).getInstallationToken(987L);
        verify(f.git).fetch(any(), eq("x-access-token"), eq("temporary-token"));
    }

    @Test
    void publicRepositoryDoesNotRequestGitHubCredentials() throws Exception {
        Fixture f = fixture(MonitoringType.POLLING, "same");
        when(f.git.repositoryExists(any())).thenReturn(true);
        when(f.git.getRemoteBranchHead(any(), eq("main"))).thenReturn("same");

        f.service.sync(1L);

        verify(f.token, never()).getInstallationToken(anyLong());
        verify(f.git).fetch(any(), eq("x-access-token"), isNull());
    }

    @Test void unchangedDefaultHeadStillNotifiesForNonDefaultBranchUpdates() throws Exception {
        Fixture f=fixture(MonitoringType.POLLING,"same");
        when(f.git.repositoryExists(any())).thenReturn(true);
        when(f.git.getRemoteBranchHead(any(),eq("main"))).thenReturn("same");
        f.service.sync(1L);
        verify(f.live).changed(f.entity.getRepoKey());
    }

    @Test void failedFetchDoesNotPublishAndReleasesTheSyncLock() throws Exception {
        Fixture f=fixture(MonitoringType.POLLING,"same");
        when(f.git.repositoryExists(any())).thenReturn(true);
        doThrow(new java.io.IOException("offline")).doNothing().when(f.git).fetch(any(),eq("x-access-token"),isNull());
        assertThrows(java.io.IOException.class,()->f.service.sync(1L));
        verify(f.live,never()).changed(any());
        when(f.git.getRemoteBranchHead(any(),eq("main"))).thenReturn("same");
        f.service.sync(1L);
    }

    @Test void overlappingSyncsReuseTheExistingPerRepositoryLock() throws Exception {
        Fixture f=fixture(MonitoringType.POLLING,"same");
        when(f.git.repositoryExists(any())).thenReturn(true);
        when(f.git.getRemoteBranchHead(any(),eq("main"))).thenReturn("same");
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(inv->{entered.countDown();assertTrue(release.await(5,java.util.concurrent.TimeUnit.SECONDS));return null;})
            .when(f.git).fetch(any(),eq("x-access-token"),isNull());
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            var first=worker.submit(()->{try{return f.service.sync(1L);}catch(Exception ex){throw new RuntimeException(ex);}});
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
            var busy=assertThrows(org.springframework.web.server.ResponseStatusException.class,()->f.service.sync(1L));
            assertEquals(429,busy.getStatusCode().value());release.countDown();first.get(5,java.util.concurrent.TimeUnit.SECONDS);
        }finally{release.countDown();worker.shutdownNow();}
    }

    private Fixture fixture(MonitoringType type, String sha) throws Exception {
        RepositoryJpaRepository repository = mock(RepositoryJpaRepository.class);
        GitRepositoryService git = mock(GitRepositoryService.class);
        GitMiningService gitMining = mock(GitMiningService.class);
        GitHubTokenService token = mock(GitHubTokenService.class);
        RefactoringAnalysisService refactoring = mock(RefactoringAnalysisService.class);
        AiCommitAnalysisService aiCommitAnalysis = mock(AiCommitAnalysisService.class);
        RepositoryEntity entity = new RepositoryEntity();
        var idField = RepositoryEntity.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, 1L);
        entity.setRepoKey(UUID.randomUUID());
        entity.setRemoteUrl("https://github.com/example/repo.git");
        entity.setDefaultBranch("main");
        Path dir = Files.createTempDirectory("repo-sync-test").resolve("repo.git");
        entity.setLocalGitDirectory(dir.toString());
        entity.setMonitoringType(type);
        entity.setLastProcessedSha(sha);
        when(repository.findById(1L)).thenReturn(Optional.of(entity));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var live=mock(com.timelapse.backend.service.live.RepositoryLiveUpdates.class);
        return new Fixture(new RepositorySyncService(repository, git, gitMining, token, refactoring, aiCommitAnalysis, mock(com.timelapse.backend.service.security.RepositoryLimits.class), live), repository, git, gitMining, token, entity, refactoring, live);
    }

    private record Fixture(RepositorySyncService service, RepositoryJpaRepository repository,
                           GitRepositoryService git, GitMiningService gitMining, GitHubTokenService token, RepositoryEntity entity,
                           RefactoringAnalysisService refactoring, com.timelapse.backend.service.live.RepositoryLiveUpdates live) {}
}
