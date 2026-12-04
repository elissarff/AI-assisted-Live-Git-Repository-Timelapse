package com.timelapse.backend.service.ai.analysis;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;

class AiRequestIdentityTest {
    @AfterEach
    void reset() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void anonymousLimitsUseRemoteAddressAndIgnoreSpoofedHeaders() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        var identity = new AiRequestIdentity();
        String first = identity.current();
        request.addHeader("X-Forwarded-For", "192.0.2.2");
        request.addHeader("X-User-Id", "another-user");
        assertEquals(first, identity.current());
        assertFalse(first.contains("192.0.2.1"));
        request.setRemoteAddr("192.0.2.2");
        assertNotEquals(first, identity.current());
    }

    @Test
    void authenticatedPrincipalKeepsAllowanceAcrossAddresses() {
        var request = new MockHttpServletRequest();
        request.setUserPrincipal(() -> "alice");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        var identity = new AiRequestIdentity();
        String first = identity.current();
        request.setRemoteAddr("192.0.2.3");
        assertEquals(first, identity.current());
        request.setUserPrincipal(() -> "bob");
        assertNotEquals(first, identity.current());
    }
}
