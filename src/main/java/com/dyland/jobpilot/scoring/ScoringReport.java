package com.dyland.jobpilot.scoring;

/**
 * @param candidates offers waiting for a verdict when the run started
 * @param failed     offers the model could not score (timeout, bad JSON...): retried next run
 */
public record ScoringReport(int candidates, int scored, int apply, int maybe, int skip,
                            int failed, long totalMs) {
}
