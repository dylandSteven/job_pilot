package com.dyland.jobpilot.offer;

import com.dyland.jobpilot.ingest.OfferSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "offer")
public class Offer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OfferSource source;

    @Column(nullable = false, length = 2048)
    private String url;

    @Column(nullable = false, length = 512)
    private String title;

    private String company;
    private String location;

    @Enumerated(EnumType.STRING)
    @Column(length = 64)
    private ContractType contract;

    @Column(name = "raw_text", columnDefinition = "TEXT")
    private String rawText;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    @Column(name = "dedup_key", nullable = false, unique = true, length = 64)
    private String dedupKey;

    @Column(name = "gmail_message_id", length = 64)
    private String gmailMessageId;

    @Column(name = "filter_passed", nullable = false)
    private boolean filterPassed;

    @Column(name = "filter_reasons", columnDefinition = "TEXT")
    private String filterReasons;

    @Enumerated(EnumType.STRING)
    @Column(name = "application_status", nullable = false, length = 16)
    private ApplicationStatus applicationStatus = ApplicationStatus.NEW;

    @Column(name = "applied_at")
    private Instant appliedAt;

    @Column(name = "application_ref")
    private String applicationRef;

    @Column(name = "application_note", columnDefinition = "TEXT")
    private String applicationNote;

    protected Offer() {
    }

    public Offer(OfferSource source, String url, String title, String company, String location,
                 ContractType contract, String rawText, Instant fetchedAt, String dedupKey,
                 String gmailMessageId, boolean filterPassed, String filterReasons) {
        this.source = source;
        this.url = truncate(url, 2048);
        this.title = truncate(title, 512);
        this.company = truncate(company, 255);
        this.location = truncate(location, 255);
        this.contract = contract;
        this.rawText = rawText;
        this.fetchedAt = fetchedAt;
        this.dedupKey = dedupKey;
        this.gmailMessageId = gmailMessageId;
        this.filterPassed = filterPassed;
        this.filterReasons = filterReasons;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    public Long getId() { return id; }
    public OfferSource getSource() { return source; }
    public String getUrl() { return url; }
    public String getTitle() { return title; }
    public String getCompany() { return company; }
    public String getLocation() { return location; }
    public ContractType getContract() { return contract; }
    public String getRawText() { return rawText; }
    public Instant getFetchedAt() { return fetchedAt; }
    public String getDedupKey() { return dedupKey; }
    public String getGmailMessageId() { return gmailMessageId; }
    /** Applies a new rule-filter result. Returns true if the decision or the reasons changed. */
    public boolean applyFilterResult(boolean passed, String reasons) {
        boolean changed = passed != filterPassed || !java.util.Objects.equals(reasons, filterReasons);
        this.filterPassed = passed;
        this.filterReasons = reasons;
        return changed;
    }

    public boolean isFilterPassed() { return filterPassed; }
    public String getFilterReasons() { return filterReasons; }

    public ApplicationStatus getApplicationStatus() { return applicationStatus; }
    public Instant getAppliedAt() { return appliedAt; }
    public String getApplicationRef() { return applicationRef; }
    public String getApplicationNote() { return applicationNote; }

    /** Marks the offer applied. Keeps the first application date if it was already applied. */
    public void markApplied(Instant when, String ref, String note) {
        if (appliedAt == null) {
            appliedAt = when;
        }
        if (applicationStatus == ApplicationStatus.NEW) {
            applicationStatus = ApplicationStatus.APPLIED;
        }
        if (ref != null && !ref.isBlank()) {
            applicationRef = truncate(ref, 255);
        }
        if (note != null && !note.isBlank()) {
            applicationNote = note;
        }
    }

    /** Later steps: INTERVIEW, OFFER, REJECTED, WITHDRAWN (or back to NEW if marked by mistake). */
    public void changeStatus(ApplicationStatus status, Instant when, String note) {
        if (status == ApplicationStatus.NEW) {
            appliedAt = null;
            applicationRef = null;
        } else if (appliedAt == null) {
            appliedAt = when;
        }
        applicationStatus = status;
        if (note != null && !note.isBlank()) {
            applicationNote = note;
        }
    }

    public boolean isApplied() { return applicationStatus != ApplicationStatus.NEW; }
}
