package com.dyland.jobpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "jobpilot")
public record JobPilotProperties(String rulesFile, String profileFile, Gmail gmail, Ingest ingest, Llm llm) {

    public record Gmail(boolean enabled, String credentialsFile, String tokensDir, String query,
                        int maxMessages, String dumpDir) {
    }

    public record Ingest(boolean scheduled, String cron, String zone) {
    }

    public record Llm(Ollama ollama, String promptsDir) {
    }

    public record Ollama(String baseUrl, String model, int timeoutSeconds) {
    }
}
