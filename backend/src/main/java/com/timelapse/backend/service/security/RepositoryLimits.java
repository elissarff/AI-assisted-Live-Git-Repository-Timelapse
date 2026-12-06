package com.timelapse.backend.service.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Single-VM resource admission; independent of the existing AI budgets. */
@Component
public class RepositoryLimits {
    private final Semaphore syncs;
    private final long maxRepositoryBytes;
    private final int maxRepositories;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public RepositoryLimits(ObjectMapper mapper,
            @Value("${app.limits.sync-concurrent:2}") int concurrent,
            @Value("${app.limits.repository-bytes:268435456}") long bytes,
            @Value("${app.limits.repositories:100}") int repositories) {
        if (concurrent < 1 || bytes < 1 || repositories < 1) throw new IllegalArgumentException("Invalid resource limits");
        this.mapper = mapper;
        syncs = new Semaphore(concurrent);
        maxRepositoryBytes = bytes;
        maxRepositories = repositories;
    }

    public void checkRegistration(long count) {
        if (count >= maxRepositories) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Repository capacity reached. Contact the operator.");
    }

    public void acquireSync() {
        if (!syncs.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Repository sync capacity is busy. Try again shortly.");
    }

    public void releaseSync() { syncs.release(); }

    public void checkRemoteSize(String remoteUrl, String token) throws Exception {
        // RepositoryService validates github.com imports; validate again before sending a token.
        URI remote = URI.create(remoteUrl);
        if (!"https".equals(remote.getScheme()) || !"github.com".equals(remote.getHost())
                || remote.getPort() != -1 || remote.getUserInfo() != null
                || !remote.getPath().matches("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
            throw new IllegalArgumentException("Unsupported repository URL");
        }
        String name = remote.getPath().replaceFirst("\\.git$", "");
        var request = HttpRequest.newBuilder(URI.create("https://api.github.com/repos" + name))
                .timeout(Duration.ofSeconds(15)).header("Accept", "application/vnd.github+json")
                .header("User-Agent", "GitLapse");
        if (token != null && !token.isBlank()) request.header("Authorization", "Bearer " + token);
        var response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Unable to verify repository size with GitHub. Try again later.");
        var size = mapper.readTree(response.body()).get("size");
        if (size == null || !size.canConvertToLong() || size.asLong() < 0)
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "GitHub did not report repository size");
        if (size.asLong() > maxRepositoryBytes / 1024) throw new ResponseStatusException(
                HttpStatus.PAYLOAD_TOO_LARGE, "Repository exceeds the configured import size limit");
    }
}
