package com.timelapse.backend.service.ai.analysis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
public class AiRequestIdentity {

    public String current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return digest("internal");
        }
        var request = attributes.getRequest();
        var principal = request.getUserPrincipal();
        // Never trust a caller-supplied user ID or Forwarded/X-Forwarded-For header here.
        // A trusted reverse proxy/container may resolve remoteAddr before this point.
        return digest(principal == null ? "ip:" + request.getRemoteAddr() : "user:" + principal.getName());
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
