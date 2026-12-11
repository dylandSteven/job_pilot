package com.dyland.jobpilot.ingest;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "processed_email")
public class ProcessedEmail {

    @Id
    @Column(name = "message_id", length = 64)
    private String messageId;

    @Column(length = 32)
    private String source;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    @Column(name = "offers_found", nullable = false)
    private int offersFound;

    protected ProcessedEmail() {
    }

    public ProcessedEmail(String messageId, String source, Instant processedAt, int offersFound) {
        this.messageId = messageId;
        this.source = source;
        this.processedAt = processedAt;
        this.offersFound = offersFound;
    }

    public String getMessageId() { return messageId; }
    public int getOffersFound() { return offersFound; }
}
