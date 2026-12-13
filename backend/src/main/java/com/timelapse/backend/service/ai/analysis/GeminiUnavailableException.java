package com.timelapse.backend.service.ai.analysis;

/** A temporary provider failure; try another configured model within the request deadline. */
final class GeminiUnavailableException extends IllegalStateException {
    GeminiUnavailableException(int status) {
        super("Gemini temporarily unavailable (HTTP " + status + ")");
    }
}
