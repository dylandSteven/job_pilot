package com.dyland.jobpilot.llm;

/**
 * {@code modelUsed}, token counts and {@code durationMs} feed the per-offer cost log (verdict table).
 */
public record LlmResponse(String text, String modelUsed, LlmTier tier,
                          int inputTokens, int outputTokens, long durationMs) {
}
