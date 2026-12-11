package com.dyland.jobpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "jobpilot")
public record JobPilotProperties(String rulesFile, Gmail gmail, Ingest ingest) {

    public record Gmail(boolean enabled, String credentialsFile, String tokensDir, String query,
                        int maxMessages, String dumpDir) {
    }

    public record Ingest(boolean scheduled, String cron, String zone) {
    }
}
