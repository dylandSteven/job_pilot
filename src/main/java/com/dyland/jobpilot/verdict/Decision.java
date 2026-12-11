package com.dyland.jobpilot.verdict;

/** What to do with an offer after scoring. Stored as text (EnumType.STRING). */
public enum Decision {
    APPLY,
    MAYBE,
    SKIP;

    /** fit_score 8-10 -> APPLY, 5-7 -> MAYBE, 0-4 -> SKIP. */
    public static Decision fromScore(int fitScore) {
        if (fitScore >= 8) {
            return APPLY;
        }
        if (fitScore >= 5) {
            return MAYBE;
        }
        return SKIP;
    }
}
