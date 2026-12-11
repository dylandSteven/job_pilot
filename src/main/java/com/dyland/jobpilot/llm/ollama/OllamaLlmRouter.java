package com.dyland.jobpilot.llm.ollama;

import com.dyland.jobpilot.config.JobPilotProperties;
import com.dyland.jobpilot.llm.LlmException;
import com.dyland.jobpilot.llm.LlmRequest;
import com.dyland.jobpilot.llm.LlmResponse;
import com.dyland.jobpilot.llm.LlmRouter;
import com.dyland.jobpilot.llm.LlmTier;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * First LlmRouter: everything goes to the local Ollama model (tier LOCAL).
 * Later a real router can try Ollama first and escalate to Haiku/Gemini when needed.
 */
@Component
public class OllamaLlmRouter implements LlmRouter {

    private static final Logger log = LoggerFactory.getLogger(OllamaLlmRouter.class);

    private final RestClient http;
    private final ObjectMapper json;
    private final String model;

    public OllamaLlmRouter(JobPilotProperties properties, RestClient.Builder builder, ObjectMapper json) {
        JobPilotProperties.Ollama cfg = properties.llm().ollama();
        this.model = cfg.model();
        this.json = json;

        // Without a read timeout a stuck Ollama would block the scoring run forever.
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(cfg.timeoutSeconds()));

        this.http = builder.baseUrl(cfg.baseUrl()).requestFactory(factory).build();
    }

    @Override
    public LlmResponse complete(LlmRequest request) {
        if (request.minimumTier() != null && request.minimumTier() != LlmTier.LOCAL) {
            throw new LlmException("No provider configured for tier " + request.minimumTier());
        }

        OllamaChatRequest body = new OllamaChatRequest(
                model,
                false,                 // stream: one complete answer
                false,                 // think: no "Thinking..." text
                options(request),
                messages(request),
                schema(request));

        OllamaChatResponse res;
        try {
            res = http.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(OllamaChatResponse.class);
        } catch (RestClientException e) {
            // Covers: Ollama not running, timeout, 404 model not found, 500...
            throw new LlmException("Ollama call failed (" + model + "): " + e.getMessage(), e);
        }

        if (res == null || res.message() == null || res.message().content() == null) {
            throw new LlmException("Ollama returned an empty answer");
        }
        if ("length".equals(res.doneReason())) {
            // The answer hit num_predict and was cut: the JSON inside is incomplete.
            throw new LlmException("Ollama answer was truncated (done_reason=length)");
        }

        long durationMs = res.totalDuration() == null ? 0 : res.totalDuration() / 1_000_000;
        log.debug("Ollama {} answered in {} ms ({} in / {} out tokens)",
                res.model(), durationMs, res.promptEvalCount(), res.evalCount());

        return new LlmResponse(
                res.message().content(),
                res.model(),
                LlmTier.LOCAL,
                res.promptEvalCount() == null ? 0 : res.promptEvalCount(),
                res.evalCount() == null ? 0 : res.evalCount(),
                durationMs);
    }

    private static Map<String, Object> options(LlmRequest request) {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("temperature", 0);      // same input -> same answer
        if (request.maxTokens() > 0) {
            options.put("num_predict", request.maxTokens());
        }
        return options;
    }

    private static List<OllamaMessage> messages(LlmRequest request) {
        List<OllamaMessage> messages = new ArrayList<>();
        if (request.systemPrompt() != null && !request.systemPrompt().isBlank()) {
            messages.add(OllamaMessage.system(request.systemPrompt()));
        }
        messages.add(OllamaMessage.user(request.userPrompt()));
        return messages;
    }

    private JsonNode schema(LlmRequest request) {
        if (request.jsonSchema() == null || request.jsonSchema().isBlank()) {
            return null;
        }
        try {
            return json.readTree(request.jsonSchema());
        } catch (JsonProcessingException e) {
            throw new LlmException("Invalid JSON schema in LlmRequest", e);
        }
    }
}
