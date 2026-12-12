package com.dyland.jobpilot.letter;

/** @param candidates APPLY offers without a letter before this run */
public record LetterReport(int candidates, int written, int failed, long totalMs) {
}
