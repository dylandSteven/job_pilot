package com.dyland.jobpilot.verdict;

import com.dyland.jobpilot.offer.Offer;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;

/** One model's judgement of one offer. An offer can have several (e.g. re-scored with another model). */
@Entity
@Table(name = "verdict")
public class Verdict {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Many verdicts -> one offer. LAZY: loading a verdict doesn't load the offer until you call getOffer().
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "offer_id", nullable = false)
    private Offer offer;

    @Column(nullable = false)
    private boolean eligible;

    @Column(name = "fit_score", nullable = false)
    private int fitScore;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Decision decision;

    @Column(columnDefinition = "TEXT")
    private String reasons;

    @Column(name = "model_used", nullable = false, length = 64)
    private String modelUsed;

    @Column(name = "input_tokens")
    private Integer inputTokens;

    @Column(name = "output_tokens")
    private Integer outputTokens;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Verdict() {
        // for JPA
    }

    public Verdict(Offer offer, boolean eligible, int fitScore, Decision decision, String reasons,
                   String modelUsed, Integer inputTokens, Integer outputTokens, Long durationMs, Instant createdAt) {
        if (fitScore < 0 || fitScore > 10) {
            throw new IllegalArgumentException("fitScore must be 0-10, got " + fitScore);
        }
        this.offer = offer;
        this.eligible = eligible;
        this.fitScore = fitScore;
        this.decision = decision;
        this.reasons = reasons;
        this.modelUsed = modelUsed;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.durationMs = durationMs;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public Offer getOffer() { return offer; }
    public boolean isEligible() { return eligible; }
    public int getFitScore() { return fitScore; }
    public Decision getDecision() { return decision; }
    public String getReasons() { return reasons; }
    public String getModelUsed() { return modelUsed; }
    public Integer getInputTokens() { return inputTokens; }
    public Integer getOutputTokens() { return outputTokens; }
    public Long getDurationMs() { return durationMs; }
    public Instant getCreatedAt() { return createdAt; }
}
