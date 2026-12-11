package com.dyland.jobpilot.llm;

/**
 * Seam for stages 3-4. Implementations route a request to the cheapest tier that can
 * handle it (local Ollama, then Haiku, then Sonnet). Not implemented in module 1.
 */
public interface LlmRouter {

    LlmResponse complete(LlmRequest request);
}
