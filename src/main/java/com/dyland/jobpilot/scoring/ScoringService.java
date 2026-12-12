package com.dyland.jobpilot.scoring;

import com.dyland.jobpilot.config.JobPilotProperties;
import com.dyland.jobpilot.llm.LlmException;
import com.dyland.jobpilot.llm.LlmRequest;
import com.dyland.jobpilot.llm.LlmResponse;
import com.dyland.jobpilot.llm.LlmRouter;
import com.dyland.jobpilot.llm.LlmTier;
import com.dyland.jobpilot.offer.ContractType;
import com.dyland.jobpilot.offer.Offer;
import com.dyland.jobpilot.offer.OfferRepository;
import com.dyland.jobpilot.verdict.Decision;
import com.dyland.jobpilot.verdict.Verdict;
import com.dyland.jobpilot.verdict.VerdictRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * Stage 3: the second filter. Sends each offer that passed the rules to the
 * model and stores a Verdict.
 *
 * <p>
 * No @Transactional on run(): a run lasts minutes (one model call per offer),
 * and holding a
 * database transaction open that long is a bad idea. Each save() commits on its
 * own, so if the
 * run stops halfway, the verdicts already saved are kept and the rest are
 * scored next time.
 */
@Service
public class ScoringService {

    private static final Logger log = LoggerFactory.getLogger(ScoringService.class);

    static final String SYSTEM_PROMPT_FILE = "score-offer-system.txt";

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

    /**
     * Card text longer than this is cut: protects against parser junk (whole emails
     * in raw_text).
     */
    private static final int MAX_TEXT_CHARS = 1500;
    private static final int MAX_ANSWER_TOKENS = 400;

    private final LlmRouter llm;
    private final OfferRepository offers;
    private final VerdictRepository verdicts;
    private final ObjectMapper json;
    private final Path promptsDir;

    public ScoringService(LlmRouter llm, OfferRepository offers, VerdictRepository verdicts,
            ObjectMapper json, JobPilotProperties properties) {
        this.llm = llm;
        this.offers = offers;
        this.verdicts = verdicts;
        this.json = json;
        this.promptsDir = Path.of(properties.llm().promptsDir());
    }

    /** Scores at most {@code limit} unscored offers, newest first. */
    public ScoringReport run(int limit) {
        long start = System.currentTimeMillis();
        String systemPrompt = readPrompt(); // read once per run: edit the file, no restart needed

        List<Offer> queue = offers.findUnscored();
        List<Offer> batch = queue.subList(0, Math.min(limit, queue.size()));
        log.info("Scoring {} of {} unscored offers", batch.size(), queue.size());

        int scored = 0, apply = 0, maybe = 0, skip = 0, failed = 0;
        for (Offer offer : batch) {
            try {
                Verdict verdict = score(offer, systemPrompt);
                verdicts.save(verdict);
                scored++;
                switch (verdict.getDecision()) {
                    case APPLY -> apply++;
                    case MAYBE -> maybe++;
                    case SKIP -> skip++;
                }
                log.info("[{}] {} - {} | score {} -> {}", offer.getId(), offer.getTitle(),
                        offer.getCompany(), verdict.getFitScore(), verdict.getDecision());
            } catch (LlmException | InvalidAnswerException e) {
                // One bad answer must not stop the run. No verdict saved = retried next run.
                failed++;
                log.warn("[{}] {} not scored: {}", offer.getId(), offer.getTitle(), e.getMessage());
            }
        }

        ScoringReport report = new ScoringReport(queue.size(), scored, apply, maybe, skip, failed,
                System.currentTimeMillis() - start);
        log.info("Scoring finished: {}", report);
        return report;
    }

    Verdict score(Offer offer, String systemPrompt) {
        LlmResponse response = llm.complete(new LlmRequest(
                systemPrompt, userMessage(offer), LlmTier.LOCAL, SCORE_SCHEMA, MAX_ANSWER_TOKENS));

        // Second parse: the model's answer is a JSON string inside Ollama's JSON.
        JsonNode answer;
        try {
            answer = json.readTree(response.text());
        } catch (JsonProcessingException e) {
            throw new InvalidAnswerException("answer is not valid JSON: " + abbreviate(response.text()));
        }
        JsonNode score = answer.get("fit_score");
        if (score == null || !score.canConvertToInt()) {
            throw new InvalidAnswerException("missing or non-integer fit_score: " + abbreviate(response.text()));
        }
        int fitScore = score.asInt();
        if (fitScore < 0 || fitScore > 10) {
            throw new InvalidAnswerException("fit_score out of range: " + fitScore);
        }

        return new Verdict(
                offer,
                answer.path("eligible").asBoolean(fitScore >= 5),
                fitScore,
                Decision.fromScore(fitScore),
                answer.path("reason").asText(""),
                response.modelUsed(),
                response.inputTokens(),
                response.outputTokens(),
                response.durationMs(),
                Instant.now());
    }

    /** What the model sees about one offer. Only facts we have; no guessing. */
    public static String userMessage(Offer offer) {
        StringBuilder sb = new StringBuilder();
        sb.append("Title: ").append(offer.getTitle()).append('\n');
        if (offer.getCompany() != null && !offer.getCompany().isBlank()) {
            sb.append("Company: ").append(offer.getCompany()).append('\n');
        }
        if (offer.getLocation() != null && !offer.getLocation().isBlank()) {
            sb.append("Location: ").append(offer.getLocation()).append('\n');
        }
        if (offer.getContract() != null && offer.getContract() != ContractType.UNKNOWN) {
            sb.append("Contract: ").append(offer.getContract()).append('\n');
        }
        String text = offer.getRawText();
        if (text != null && !text.isBlank()) {
            if (text.length() > MAX_TEXT_CHARS) {
                text = text.substring(0, MAX_TEXT_CHARS) + " [...]";
            }
            sb.append("Extra text from the job alert:\n").append(text);
        }
        return sb.toString();
    }

    private String readPrompt() {
        Path file = promptsDir.resolve(SYSTEM_PROMPT_FILE);
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Scoring prompt not found: " + file.toAbsolutePath(), e);
        }
    }

    private static String abbreviate(String s) {
        return s == null ? "null" : s.length() <= 200 ? s : s.substring(0, 200) + "...";
    }

    /** The model answered, but not with something we can use. */
    static class InvalidAnswerException extends RuntimeException {
        InvalidAnswerException(String message) {
            super(message);
        }
    }
}
