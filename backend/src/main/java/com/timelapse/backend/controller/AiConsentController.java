package com.timelapse.backend.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.timelapse.backend.service.ai.analysis.AiConsentService;

import jakarta.servlet.http.HttpSession;

@RestController
@RequestMapping("/api/repositories/{repoKey}/ai/consent")
public class AiConsentController {

    private static final String CSRF = AiConsentController.class.getName() + ".csrf";
    private final AiConsentService consent;

    public record ConsentResponse(boolean required, boolean allowed, String provider, String noticeVersion, String csrfToken) {}

    public AiConsentController(AiConsentService consent) {
        this.consent = consent;
    }

    private ResponseEntity<ConsentResponse> response(AiConsentService.Status value, HttpSession session) {
        String token;
        synchronized (session) {
            token = (String) session.getAttribute(CSRF);
            if (token == null) {
                token = UUID.randomUUID().toString();
                session.setAttribute(CSRF, token);
            }
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ConsentResponse(
                value.required(), value.allowed(), value.provider(), value.noticeVersion(), token));
    }

    @GetMapping
    public ResponseEntity<ConsentResponse> get(@PathVariable UUID repoKey, HttpSession session) {
        return response(consent.status(repoKey), session);
    }

    @PutMapping
    public ResponseEntity<ConsentResponse> update(@PathVariable UUID repoKey, @RequestBody AiConsentService.Update update,
            @RequestHeader(value = "X-AI-Consent-Token", required = false) String token, HttpSession session) {
        String expected = (String) session.getAttribute(CSRF);
        if (expected == null || token == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Reload the AI sharing notice before changing consent");
        }
        return response(consent.update(repoKey, update), session);
    }
}
