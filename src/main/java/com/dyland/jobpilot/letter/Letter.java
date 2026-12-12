package com.dyland.jobpilot.letter;

import com.dyland.jobpilot.offer.Offer;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/** A cover letter written for one offer. An offer can have several; the newest is the current one. */
@Entity
@Table(name = "letter")
public class Letter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "offer_id", nullable = false)
    private Offer offer;

    // No @Enumerated: the converter stores "fr" / "es" / "en" to match the CHECK constraint.
    @Convert(converter = LetterLanguage.DbConverter.class)
    @Column(nullable = false, length = 2)
    private LetterLanguage language;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String body;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private LetterStatus status;

    @Column(name = "model_used", length = 64)
    private String modelUsed;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Letter() {
        // for JPA
    }

    /** A new letter always starts as DRAFT. */
    public Letter(Offer offer, LetterLanguage language, String body, String modelUsed, Long durationMs) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("letter body is empty");
        }
        this.offer = offer;
        this.language = language;
        this.body = body;
        this.modelUsed = modelUsed;
        this.durationMs = durationMs;
        this.status = LetterStatus.DRAFT;
    }

    // Hibernate inserts every column, so the DB "DEFAULT now()" never applies: set the dates here.
    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    /** You read it and it's good to send. */
    public void approve() {
        if (status != LetterStatus.DRAFT) {
            throw new IllegalStateException("only a DRAFT can be approved, this letter is " + status);
        }
        status = LetterStatus.APPROVED;
    }

    /** You sent it yourself (the tool never sends anything). */
    public void markSent() {
        if (status != LetterStatus.APPROVED) {
            throw new IllegalStateException("approve the letter before marking it sent, it is " + status);
        }
        status = LetterStatus.SENT;
    }

    /** You edited the text by hand: it goes back to DRAFT until you approve it again. */
    public void edit(String newBody) {
        if (newBody == null || newBody.isBlank()) {
            throw new IllegalArgumentException("letter body is empty");
        }
        if (status == LetterStatus.SENT) {
            throw new IllegalStateException("a sent letter can't be edited");
        }
        body = newBody;
        status = LetterStatus.DRAFT;
    }

    public Long getId() { return id; }
    public Offer getOffer() { return offer; }
    public LetterLanguage getLanguage() { return language; }
    public String getBody() { return body; }
    public LetterStatus getStatus() { return status; }
    public String getModelUsed() { return modelUsed; }
    public Long getDurationMs() { return durationMs; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
