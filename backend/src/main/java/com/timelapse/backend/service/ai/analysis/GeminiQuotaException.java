package com.timelapse.backend.service.ai.analysis;

/**
 * Structured quota feedback used to avoid calling an already exhausted model
 * again.
 */
final class GeminiQuotaException extends IllegalStateException {

    private final boolean daily;
    private final long retryAfterMillis;

    GeminiQuotaException(boolean daily, long retryAfterMillis) {
        super("Gemini free-tier quota exceeded (429)");
        this.daily = daily;
        this.retryAfterMillis = Math.max(1000, Math.min(86400000, retryAfterMillis));
    }

    boolean daily() {
        return daily;
    }

    long retryAfterMillis() {
        return retryAfterMillis;
    }
}
