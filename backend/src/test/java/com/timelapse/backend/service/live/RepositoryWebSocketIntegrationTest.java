package com.timelapse.backend.service.live;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.jgit.api.Git;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.RepositorySyncService;
import com.timelapse.backend.service.git.GitRepositoryService;
import com.timelapse.backend.types.MonitoringType;
import com.timelapse.backend.types.RepositoryVisibility;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "LIVE_TEST_DATABASE_URL", matches = ".+")
class RepositoryWebSocketIntegrationTest {

    @LocalServerPort
    int port;
    @TempDir
    Path directory;
    @Autowired
    RepositoryJpaRepository repositories;
    @Autowired
    RepositorySyncService sync;
    @Autowired
    GitRepositoryService gitService;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("LIVE_TEST_DATABASE_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("LIVE_TEST_DATABASE_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("LIVE_TEST_DATABASE_PASSWORD"));
        properties.add("app.frontend.origin", () -> "http://localhost:5173");
        properties.add("app.repository.poll-interval-ms", () -> "500");
        // Pre-existing clones must keep polling even above the initial import cap.
        properties.add("app.limits.repository-bytes", () -> "1");
        properties.add("app.ai.gemini.api-key", () -> "");
    }

    String commit(Git remote, String text) throws Exception {
        Files.writeString(remote.getRepository().getWorkTree().toPath().resolve("data.txt"), text);
        remote.add().addFilepattern(".").call();
        return remote.commit().setMessage(text).setAuthor("Live test", "live@example.test").call().name();
    }

    void update(BlockingQueue<String> messages, UUID repository) throws Exception {
        String message = messages.poll(10, TimeUnit.SECONDS);
        assertNotNull(message, "Successful sync must reach the real WebSocket");
        assertTrue(message.contains("repository.updated"));
        assertTrue(message.contains(repository.toString()));
    }

    @Test
    void scheduledPollingFetchesDummyCommitsAndDeliversLiveUpdates() throws Exception {
        Path remotePath = directory.resolve("polling-remote"), bare = directory.resolve("polling-clone.git");
        try (var remote = Git.init().setDirectory(remotePath.toFile()).setInitialBranch("main").call()) {
            String initial = commit(remote, "initial");
            try (var clone = Git.cloneRepository().setURI(remotePath.toUri().toString())
                    .setDirectory(bare.toFile()).setBare(true).call()) {
            }
            var repository = new RepositoryEntity();
            repository.setRepoKey(UUID.randomUUID());
            repository.setName("dummy-polling-test");
            repository.setRemoteUrl(remotePath.toUri().toString());
            repository.setLocalGitDirectory(bare.toString());
            repository.setDefaultBranch("main");
            repository.setLastProcessedSha(initial);
            repository.setMonitoringType(MonitoringType.POLLING);
            repository.setVisibility(RepositoryVisibility.PUBLIC);
            repository = repositories.saveAndFlush(repository);
            var messages = new LinkedBlockingQueue<String>();
            var listener = new WebSocket.Listener() {
                @Override
                public void onOpen(WebSocket socket) {
                    socket.request(1);
                }

                @Override
                public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
                    messages.add(text.toString());
                    socket.request(1);
                    return null;
                }
            };
            URI uri = URI.create("ws://localhost:" + port + "/api/repositories/" + repository.getRepoKey() + "/live");
            WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder()
                    .header("Origin", "http://localhost:5173").buildAsync(uri, listener).get(10, TimeUnit.SECONDS);
            try {
                for (String text : java.util.List.of("second commit", "third commit")) {
                    String latest = commit(remote, text);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                    boolean observed = false;
                    while (System.nanoTime() < deadline) {
                        String message = messages.poll(1, TimeUnit.SECONDS);
                        if (message != null && message.contains("repository.updated")
                                && message.contains(repository.getRepoKey().toString())
                                && latest.equals(repositories.findById(repository.getId()).orElseThrow().getLastProcessedSha())) {
                            observed = true;
                            break;
                        }
                    }
                    assertTrue(observed, "Scheduled polling must persist the new commit and notify the connected client");
                    assertEquals(latest, gitService.getRemoteBranchHead(bare, "main"));
                }
                // No sync or poll method is called by this test: the scheduler does all fetching.
            } finally {
                // Stop monitoring before removing the fixture.
                repository.setMonitoringType(MonitoringType.WEBHOOK);
                repositories.saveAndFlush(repository);
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
                repositories.delete(repository);
            }
        }
    }

    @Test
    void existingSyncPublishesBranchPushCreationDeletionForcePushAndReconnect() throws Exception {
        Path remotePath = directory.resolve("remote"), bare = directory.resolve("clone.git");
        try (var remote = Git.init().setDirectory(remotePath.toFile()).setInitialBranch("main").call()) {
            String initial = commit(remote, "initial");
            String remoteUri = remotePath.toUri().toString();
            try (var clone = Git.cloneRepository().setURI(remoteUri).setDirectory(bare.toFile()).setBare(true).call()) {
            }
            var repository = new RepositoryEntity();
            repository.setRepoKey(UUID.randomUUID());
            repository.setName("ws-test");
            repository.setRemoteUrl(remoteUri);
            repository.setLocalGitDirectory(bare.toString());
            repository.setDefaultBranch("main");
            repository.setLastProcessedSha(initial);
            repository.setMonitoringType(MonitoringType.WEBHOOK);
            repository.setVisibility(RepositoryVisibility.PUBLIC);
            repository = repositories.saveAndFlush(repository);
            var messages = new LinkedBlockingQueue<String>();
            var listener = new WebSocket.Listener() {
                @Override
                public void onOpen(WebSocket socket) {
                    socket.request(1);
                }

                @Override
                public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
                    messages.add(text.toString());
                    socket.request(1);
                    return null;
                }
            };
            var client = HttpClient.newHttpClient();
            URI uri = URI.create("ws://localhost:" + port + "/api/repositories/" + repository.getRepoKey() + "/live");
            WebSocket socket = client.newWebSocketBuilder().header("Origin", "http://localhost:5173").buildAsync(uri, listener).get(10, TimeUnit.SECONDS);
            try {
                var rejected = assertThrows(ExecutionException.class, () -> client.newWebSocketBuilder().header("Origin", "https://untrusted.invalid").buildAsync(uri, listener).get(10, TimeUnit.SECONDS));
                assertEquals(403, ((WebSocketHandshakeException) rejected.getCause()).getResponse().statusCode());
                remote.checkout().setCreateBranch(true).setName("feature/live").call();
                commit(remote, "feature");
                assertFalse(sync.sync(repository.getId()).changed());
                update(messages, repository.getRepoKey());
                assertTrue(gitService.listBranches(bare).contains("feature/live"));
                remote.checkout().setName("main").call();
                String latest = commit(remote, "main update");
                assertTrue(sync.sync(repository.getId()).changed());
                update(messages, repository.getRepoKey());
                assertEquals(latest, repositories.findById(repository.getId()).orElseThrow().getLastProcessedSha());
                remote.branchDelete().setBranchNames("feature/live").setForce(true).call();
                assertFalse(sync.sync(repository.getId()).changed());
                update(messages, repository.getRepoKey());
                assertFalse(gitService.listBranches(bare).contains("feature/live"));
                remote.reset().setMode(org.eclipse.jgit.api.ResetCommand.ResetType.HARD).setRef(initial).call();
                assertTrue(sync.sync(repository.getId()).changed());
                update(messages, repository.getRepoKey());
                assertEquals(initial, gitService.getRemoteBranchHead(bare, "main"));
                try (var clone = Git.open(bare.toFile())) {
                    var config = clone.getRepository().getConfig();
                    config.setString("remote", "origin", "url", directory.resolve("missing").toUri().toString());
                    config.save();
                    Long id = repository.getId();
                    assertThrows(Exception.class, () -> sync.sync(id));
                    assertNull(messages.poll(2, TimeUnit.SECONDS));
                    config.setString("remote", "origin", "url", remoteUri);
                    config.save();
                }
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "reconnect").get(5, TimeUnit.SECONDS);
                socket = client.newWebSocketBuilder().header("Origin", "http://localhost:5173").buildAsync(uri, listener).get(10, TimeUnit.SECONDS);
                sync.sync(repository.getId());
                update(messages, repository.getRepoKey());
            } finally {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
                repositories.delete(repository);
            }
        }
    }
}
