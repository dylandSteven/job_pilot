package com.dyland.jobpilot.ingest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "jobpilot.ingest", name = "scheduled", havingValue = "true")
public class IngestionScheduler {

    private final IngestionService ingestionService;

    public IngestionScheduler(IngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @Scheduled(cron = "${jobpilot.ingest.cron}", zone = "${jobpilot.ingest.zone}")
    public void daily() {
        ingestionService.run();
    }
}
