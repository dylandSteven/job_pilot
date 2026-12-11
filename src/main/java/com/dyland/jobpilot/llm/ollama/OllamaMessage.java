package com.dyland.jobpilot.llm.ollama;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** One chat message: role is "system", "user" or "assistant". */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OllamaMessage(String role, String content) {

    public static OllamaMessage system(String content) {
        return new OllamaMessage("system", content);
    }

    public static OllamaMessage user(String content) {
        return new OllamaMessage("user", content);
    }
}
