package com.dyland.jobpilot.ingest;

import java.time.Instant;

/** One alert email as fetched from the mailbox, before parsing. */
public record RawEmail(String messageId, String from, String subject, String html, Instant receivedAt) {
}
