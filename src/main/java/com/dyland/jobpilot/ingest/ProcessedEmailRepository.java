package com.dyland.jobpilot.ingest;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ProcessedEmailRepository extends JpaRepository<ProcessedEmail, String> {
}
