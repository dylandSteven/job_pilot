package com.dyland.jobpilot.llm;

public enum LlmTier {
    /** Ollama (Qwen / Llama), free. Bulk scoring. */
    LOCAL,
    /** claude-haiku-5-5, very cheap. Fallback scoring, ambiguous emails. */
    CHEAP,
    /** claude-sonnet-5-5. Letters and form answers for top matches only. */
    QUALITY
}
