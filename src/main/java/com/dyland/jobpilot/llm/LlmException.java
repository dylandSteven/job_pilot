package com.dyland.jobpilot.llm;

/** Any failure talking to a model: unreachable, timeout, HTTP error, truncated answer. */
public class LlmException extends RuntimeException {

    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}
