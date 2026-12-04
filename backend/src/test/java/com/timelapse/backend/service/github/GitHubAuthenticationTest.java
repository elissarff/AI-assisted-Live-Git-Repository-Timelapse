package com.timelapse.backend.service.github;

import com.timelapse.backend.config.GitProperties;
import com.timelapse.backend.exception.GitHubApiException;
import com.timelapse.backend.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GitHubAuthenticationTest {
    @Test
    void missingAppIdFailsBeforeSigningOrCallingGitHub() {
        var properties = new GitProperties(".", "", "not-a-key", "", "");
        var service = new GitHubTokenService(properties, new ObjectMapper());

        var error = assertThrows(IllegalStateException.class, service::createAppJwt);
        assertTrue(error.getMessage().contains("github.app-id is required"));
    }

    @Test
    void jwtContainsConfiguredIssuerAndValidSignature() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keyPair = generator.generateKeyPair();
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";
        var mapper = new ObjectMapper();
        var service = new GitHubTokenService(new GitProperties(".", "4936547", pem, "", ""), mapper);

        String jwt = service.createAppJwt();
        String[] parts = jwt.split("\\.");
        var claims = mapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertEquals("4936547", claims.path("iss").asText());
        long now = Instant.now().getEpochSecond();
        assertTrue(claims.path("iat").asLong() <= now - 60);
        assertTrue(claims.path("exp").asLong() > now);
        assertTrue(claims.path("exp").asLong() <= now + 600);
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(keyPair.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(verifier.verify(Base64.getUrlDecoder().decode(parts[2])));
    }

    @Test
    @SuppressWarnings("unchecked")
    void github401BecomesLoggedBadGatewayWithConfigurationAdvice() throws Exception {
        var tokens = mock(GitHubTokenService.class);
        when(tokens.createAppJwt()).thenReturn("secret-jwt");
        var client = mock(HttpClient.class);
        HttpResponse<String> upstream = mock(HttpResponse.class);
        when(upstream.statusCode()).thenReturn(401);
        when(upstream.headers()).thenReturn(HttpHeaders.of(Map.of("X-GitHub-Request-Id", java.util.List.of("test-request")), (a, b) -> true));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(upstream);
        var api = new GitHubApiService(tokens, new ObjectMapper(), client);

        var error = assertThrows(GitHubApiException.class, () -> api.getInstallation(161519797L));
        assertEquals("test-request", error.getRequestId());
        var response = new GlobalExceptionHandler().handleGitHubApi(error);
        assertEquals(HttpStatus.BAD_GATEWAY, response.getStatusCode());
        assertTrue(response.getBody().get("message").toString().contains("GITHUB_APP_ID"));
        assertFalse(response.getBody().toString().contains("secret-jwt"));
    }
}
