package com.dyland.jobpilot.llm;

/**
 * @param minimumTier lowest tier allowed to answer; the router may escalate, never go lower
 * @param jsonSchema  optional JSON schema the answer must follow (stage-3 verdicts)
 */
public record LlmRequest(String systemPrompt, String userPrompt, LlmTier minimumTier, String jsonSchema, int maxTokens) {
}
