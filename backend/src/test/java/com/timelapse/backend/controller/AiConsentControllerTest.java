package com.timelapse.backend.controller;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

import com.timelapse.backend.service.ai.analysis.AiConsentService;

class AiConsentControllerTest {

    @Test
    void consentChangesRequireTheSessionTokenButPreferenceIsRepositoryScoped() {
        var service = mock(AiConsentService.class);
        var controller = new AiConsentController(service);
        var key = UUID.randomUUID();
        var session = new MockHttpSession();
        var change = new AiConsentService.Update(true, AiConsentService.NOTICE_VERSION);
        when(service.status(key)).thenReturn(new AiConsentService.Status(true, false, "gemini", AiConsentService.NOTICE_VERSION));
        assertThrows(ResponseStatusException.class, () -> controller.update(key, change, null, session));
        var response = controller.get(key, session);
        assertEquals("no-store", response.getHeaders().getCacheControl());
        var token = response.getBody().csrfToken();
        assertThrows(ResponseStatusException.class, () -> controller.update(key, change, "wrong", session));
        assertThrows(ResponseStatusException.class, () -> controller.update(key, change, token, new MockHttpSession()));
        verify(service, never()).update(any(), any());
        when(service.update(key, change)).thenReturn(new AiConsentService.Status(true, true, "gemini", AiConsentService.NOTICE_VERSION));
        assertTrue(controller.update(key, change, token, session).getBody().allowed());
        verify(service).update(key, change);
    }
}
