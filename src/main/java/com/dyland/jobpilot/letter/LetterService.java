package com.dyland.jobpilot.letter;

import com.dyland.jobpilot.config.JobPilotProperties;
import com.dyland.jobpilot.llm.LlmException;
import com.dyland.jobpilot.llm.LlmRequest;
import com.dyland.jobpilot.llm.LlmResponse;
import com.dyland.jobpilot.llm.LlmRouter;
import com.dyland.jobpilot.llm.LlmTier;
import com.dyland.jobpilot.offer.Offer;
import com.dyland.jobpilot.offer.OfferRepository;
import com.dyland.jobpilot.scoring.ScoringService;
import com.dyland.jobpilot.verdict.Decision;
import com.dyland.jobpilot.verdict.Verdict;
import com.dyland.jobpilot.verdict.VerdictRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * Stage 4: writes a DRAFT cover letter for offers the model said APPLY to.
 *
 * <p>The model gets the whole profile.yaml (the only facts it may use) plus the offer.
 * Like scoring, no @Transactional on the run: each letter is saved as soon as it's written.
 */
@Service
public class LetterService {

    private static final Logger log = LoggerFactory.getLogger(LetterService.class);

    static final String SYSTEM_PROMPT_FILE = "write-letter-system.txt";

    /** A one-page letter is ~350 words; French needs ~1.5 tokens per word. Margin for safety. */
    private static final int MAX_ANSWER_TOKENS = 1500;

    private final LlmRouter llm;
    private final OfferRepository offers;
    private final VerdictRepository verdicts;
    private final LetterRepository letters;
    private final Path promptsDir;
    private final Path profileFile;
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    public LetterService(LlmRouter llm, OfferRepository offers, VerdictRepository verdicts,
                         LetterRepository letters, JobPilotProperties properties) {
        this.llm = llm;
        this.offers = offers;
        this.verdicts = verdicts;
        this.letters = letters;
        this.promptsDir = Path.of(properties.llm().promptsDir());
        this.profileFile = Path.of(properties.profileFile() == null ? "config/profile.yaml" : properties.profileFile());
    }

    /** Writes a letter for at most {@code limit} APPLY offers that don't have one yet, best scores first. */
    public LetterReport generateForApplyOffers(int limit) {
        long start = System.currentTimeMillis();
        String systemPrompt = readFile(promptsDir.resolve(SYSTEM_PROMPT_FILE), "letter prompt");
        String profile = readFile(profileFile, "profile");

        // Verdicts come best score first; one offer can have several verdicts, keep it once.
        Map<Long, Offer> queue = new LinkedHashMap<>();
        for (Verdict v : verdicts.findByDecisionWithOffer(Decision.APPLY)) {
            Offer o = v.getOffer();
            // isFilterPassed: an offer rejected after a rules change keeps its old verdict, but gets no letter.
            // isApplied: no letter for an offer you already applied to.
            if (o.isFilterPassed() && !o.isApplied() && !queue.containsKey(o.getId()) && !letters.existsByOfferId(o.getId())) {
                queue.put(o.getId(), o);
            }
        }
        List<Offer> batch = new ArrayList<>(queue.values()).subList(0, Math.min(limit, queue.size()));
        log.info("Writing {} letters ({} APPLY offers without a letter)", batch.size(), queue.size());

        int written = 0, failed = 0;
        for (Offer offer : batch) {
            try {
                Letter letter = write(offer, LanguagePicker.pick(offer), systemPrompt, profile);
                letters.save(letter);
                written++;
                log.info("[{}] letter written ({}) for {} - {}", offer.getId(), letter.getLanguage().code(),
                        offer.getTitle(), offer.getCompany());
            } catch (LlmException | IllegalArgumentException e) {
                failed++;   // no letter saved = retried next run
                log.warn("[{}] no letter for {}: {}", offer.getId(), offer.getTitle(), e.getMessage());
            }
        }
        return new LetterReport(queue.size(), written, failed, System.currentTimeMillis() - start);
    }

    /** Writes a new letter for one offer (also to regenerate one you didn't like). Language optional. */
    public Letter generateFor(Long offerId, LetterLanguage forcedLanguage) {
        Offer offer = offers.findById(offerId)
                .orElseThrow(() -> new NoSuchElementException("No offer " + offerId));
        LetterLanguage language = forcedLanguage != null ? forcedLanguage : LanguagePicker.pick(offer);
        String systemPrompt = readFile(promptsDir.resolve(SYSTEM_PROMPT_FILE), "letter prompt");
        String profile = readFile(profileFile, "profile");
        return letters.save(write(offer, language, systemPrompt, profile));
    }

    /**
     * Writes the letter, then checks it with {@link LetterLint}. If forbidden words are found, asks
     * the model once more, naming those words, and keeps the version with fewer warnings.
     */
    Letter write(Offer offer, LetterLanguage language, String systemPrompt, String profile) {
        String userMessage = userMessage(offer, language, profile);
        LlmResponse first = llm.complete(new LlmRequest(systemPrompt, userMessage, LlmTier.LOCAL, null, MAX_ANSWER_TOKENS));
        String body = cleanAnswer(first.text());
        List<String> warnings = LetterLint.check(body);
        long duration = first.durationMs();

        if (!warnings.isEmpty()) {
            log.info("[{}] letter has forbidden terms {}, retrying once", offer.getId(), warnings);
            String retryMessage = userMessage + "\n\nIMPORTANT: a previous draft used these forbidden words or claims: "
                    + String.join(", ", warnings) + ". Do not use them or anything similar.";
            LlmResponse second = llm.complete(new LlmRequest(systemPrompt, retryMessage, LlmTier.LOCAL, null, MAX_ANSWER_TOKENS));
            String retryBody = cleanAnswer(second.text());
            duration += second.durationMs();
            if (!retryBody.isBlank() && LetterLint.check(retryBody).size() < warnings.size()) {
                body = retryBody;
            }
        }
        return new Letter(offer, language, body, first.modelUsed(), duration);
    }

    String userMessage(Offer offer, LetterLanguage language, String profile) {
        return """
                Write the cover letter in %s.

                Phone number to use in the signature: %s

                === CANDIDATE PROFILE (the only facts you may use about the candidate) ===
                %s

                === JOB OFFER (from a job-alert email; this is all we know about it) ===
                %s
                """.formatted(language.displayName(), phoneFor(offer, profile), profile,
                ScoringService.userMessage(offer));
    }

    /** Peruvian number for offers in Peru when the profile has one, French number otherwise. */
    String phoneFor(Offer offer, String profile) {
        try {
            JsonNode identity = yaml.readTree(profile).path("identity");
            JsonNode phones = identity.path("phones");
            if (LanguagePicker.isPeru(offer) && phones.hasNonNull("pe")) {
                return phones.get("pe").asText();
            }
            if (phones.hasNonNull("fr")) {
                return phones.get("fr").asText();
            }
            return identity.path("phone").asText("");
        } catch (IOException e) {
            throw new IllegalArgumentException("profile.yaml is not valid YAML: " + e.getMessage());
        }
    }

    /** Models sometimes wrap the text in ``` fences or add "Here is the letter:". Keep only the letter. */
    static String cleanAnswer(String text) {
        if (text == null) {
            return "";
        }
        String t = text.strip();
        t = t.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "");
        t = t.replaceFirst("(?i)^(here is|voici|aquí está)[^\\n]*:\\s*\\n", "");
        return t.strip();
    }

    private static String readFile(Path file, String what) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(what + " not found: " + file.toAbsolutePath(), e);
        }
    }
}
