package com.timelapse.backend.service.ai.analysis;

/**
 * Application rolling-minute admission limit, not an outbound provider failure.
 */
final class AiRateLimitException extends IllegalStateException {

    static final long RETRY_AFTER_MS = 61000;

    AiRateLimitException(String message) {
        super(message);
    }
}
