package com.dyland.jobpilot.llm;

/** {@code modelUsed} and token counts feed the per-offer cost log planned for the portfolio. */
public record LlmResponse(String text, String modelUsed, LlmTier tier, int inputTokens, int outputTokens) {
}
