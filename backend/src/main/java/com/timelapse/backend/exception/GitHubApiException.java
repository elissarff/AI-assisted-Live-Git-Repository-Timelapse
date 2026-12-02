package com.timelapse.backend.exception;

/** An upstream failure; deliberately excludes credentials and raw response bodies. */
public class GitHubApiException extends RuntimeException {
    private final String requestId;

    public GitHubApiException(String operation, int status, String requestId) {
        super(operation + " failed with HTTP " + status
                + (status == 401
                ? ". GitHub rejected the backend credentials. Check GITHUB_APP_ID and GITHUB_APP_PRIVATE_KEY belong to the same GitHub App, check the server clock, and restart the backend."
                : ""));
        this.requestId = requestId;
    }

    public String getRequestId() {
        return requestId;
    }
}
