package com.timelapse.backend.service.github;

import com.timelapse.backend.service.RepositoryService;
import com.timelapse.backend.service.RepositorySyncService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GitHubWebhookServiceTest {
    @Test
    void invalidWebhookSignatureIsRejectedBeforePayloadProcessing() throws Exception {
        GitHubWebhookSignatureService signatures = mock(GitHubWebhookSignatureService.class);
        when(signatures.isValid(any(byte[].class), anyString())).thenReturn(false);

        GitHubWebhookService service = new GitHubWebhookService(
                signatures,
                mock(RepositoryService.class),
                mock(RepositorySyncService.class),
                mock(GitHubInstallationService.class),
                mock(ObjectMapper.class)
        );

        assertThrows(SecurityException.class,
                () -> service.handle("push", "sha256=bad", "delivery", "{}".getBytes()));
    }

    @Test void pushUsesTheExistingSyncMethodAndUnknownRepositoriesAreIgnored() throws Exception {
        var signatures=mock(GitHubWebhookSignatureService.class);
        when(signatures.isValid(any(byte[].class),anyString())).thenReturn(true);
        var repositories=mock(RepositoryService.class);var sync=mock(RepositorySyncService.class);
        var repository=new com.timelapse.backend.entity.RepositoryEntity();
        var id=com.timelapse.backend.entity.RepositoryEntity.class.getDeclaredField("id");id.setAccessible(true);id.set(repository,1L);
        when(repositories.findByProviderRepositoryId(42L)).thenReturn(repository);
        var service=new GitHubWebhookService(signatures,repositories,sync,mock(GitHubInstallationService.class),new ObjectMapper());
        byte[] payload="{\"repository\":{\"id\":42,\"full_name\":\"owner/repo\",\"clone_url\":\"https://github.com/owner/repo.git\",\"default_branch\":\"main\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        service.handle("push","valid","delivery",payload);service.handle("push","valid","delivery",payload);
        verify(sync,times(2)).sync(1L);
        when(repositories.findByProviderRepositoryId(42L)).thenReturn(null);
        service.handle("push","valid","unknown",payload);verifyNoMoreInteractions(sync);
        assertThrows(IllegalArgumentException.class,()->service.handle("push","valid","bad","invalid".getBytes()));
    }
}
