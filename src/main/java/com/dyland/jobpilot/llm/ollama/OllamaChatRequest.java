package com.dyland.jobpilot.llm.ollama;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Body of POST /api/chat, the same JSON you sent with curl.
 * Null fields are left out of the JSON (e.g. no "format" when no schema is given).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OllamaChatRequest(
        String model,
        boolean stream,
        Boolean think,
        Map<String, Object> options,   // e.g. {"temperature": 0, "num_predict": 300}
        List<OllamaMessage> messages,
        JsonNode format) {             // a JSON schema: any JSON object, so JsonNode
}
