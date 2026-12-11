package com.dyland.jobpilot.llm;

import com.dyland.jobpilot.config.JobPilotProperties;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Development check: score one made-up offer and see the raw model answer.
 * Example: curl -X POST "localhost:8080/api/llm/try?title=Java%20Developer&company=Airbus"
 * Remove it once the scoring service exists.
 */
@RestController
@RequestMapping("/api/llm")
public class LlmTestController {

    static final String SCORE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "eligible":  { "type": "boolean" },
                "fit_score": { "type": "integer" },
                "reason":    { "type": "string" }
              },
              "required": ["eligible", "fit_score", "reason"]
            }
            """;

    private final LlmRouter llm;
    private final Path promptsDir;

    public LlmTestController(LlmRouter llm, JobPilotProperties properties) {
        this.llm = llm;
        this.promptsDir = Path.of(properties.llm().promptsDir());
    }

    @PostMapping("/try")
    public LlmResponse tryScore(@RequestParam String title,
                                @RequestParam(defaultValue = "") String company,
                                @RequestParam(defaultValue = "") String text) {
        String system = readPrompt("score-offer-system.txt");
        String user = "Offer: " + title + ". Company: " + company + "."
                + (text.isBlank() ? "" : "\nExtra text: " + text);
        return llm.complete(new LlmRequest(system, user, LlmTier.LOCAL, SCORE_SCHEMA, 400));
    }

    private String readPrompt(String name) {
        try {
            return Files.readString(promptsDir.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException("Prompt not found: " + promptsDir.resolve(name), e);
        }
    }
}
