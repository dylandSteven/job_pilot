package com.dyland.jobpilot.apply;

import com.dyland.jobpilot.letter.Letter;
import com.dyland.jobpilot.letter.LetterPdf;
import com.dyland.jobpilot.letter.LetterRepository;
import com.dyland.jobpilot.letter.LetterStatus;
import com.dyland.jobpilot.offer.ApplicationService;
import com.dyland.jobpilot.offer.Offer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * For sites the bot must not or cannot fill (LinkedIn, SmartRecruiters...): opens the offer in YOUR normal
 * browser (like clicking a link: no automation), writes the letter PDF and copies the letter text to the clipboard.
 * Plus the queue behind the review page http://localhost:8080/apply.html (one click: Applied / Skip).
 */
@RestController
@RequestMapping("/api/apply")
public class ManualApplyController {

    private static final Logger log = LoggerFactory.getLogger(ManualApplyController.class);

    private final ApplicationService applications;
    private final LetterRepository letters;
    private final Path letterDir;
    private final BatchApplyService batch;
    private final com.dyland.jobpilot.verdict.VerdictRepository verdicts;

    public ManualApplyController(ApplicationService applications, LetterRepository letters,
                                 @Value("${jobpilot.apply.letter-dir:${user.home}/.jobpilot/letters}") String letterDir,
                                 BatchApplyService batch, com.dyland.jobpilot.verdict.VerdictRepository verdicts) {
        this.applications = applications;
        this.letters = letters;
        this.letterDir = Path.of(letterDir);
        this.batch = batch;
        this.verdicts = verdicts;
    }

    /** Stops the running batch: no new form opens. Submitted ones were already marked; nothing else is. */
    @PostMapping("/batch/stop")
    public Map<String, String> stopBatch() {
        batch.stop();
        return Map.of("status", "stopping: no new form will open; close the tabs you don't want");
    }

    /** Fills every queue offer that has a filler (SuccessFactors, Hellowork), each in its own tab; you check and send. */
    @PostMapping("/batch")
    public Map<String, Object> batch(@RequestParam(defaultValue = "5") int limit) {
        List<String> skipped = new ArrayList<>();
        List<String> taken = batch.start(limit, skipped);
        return Map.of("filling", taken, "skipped", skipped,
                "next", taken.isEmpty() ? "nothing to fill automatically" :
                        "watch the log for 'forms READY', then check and submit each tab");
    }

    /** Offers to apply to: NEW, passed the filter, with an APPROVED letter (latest one per offer). */
    @GetMapping("/queue")
    public List<Map<String, Object>> queue() {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<Long, Integer> score = scores(verdicts);
        for (Letter l : byScore(letters.findByStatusWithOffer(LetterStatus.APPROVED), score)) {
            Offer o = l.getOffer();
            if (o.isApplied() || !o.isFilterPassed()) {
                continue;
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("offerId", o.getId());
            r.put("score", score.getOrDefault(o.getId(), 0));
            r.put("letterId", l.getId());
            r.put("company", o.getCompany());
            r.put("title", o.getTitle());
            r.put("location", o.getLocation());
            r.put("source", o.getSource().name());
            r.put("url", o.getUrl());
            r.put("how", how(o));
            r.put("sameJobApplied", !applications.sameJobAlreadyApplied(o).isEmpty());
            rows.add(r);
        }
        return rows;
    }


    /** Best fit score per offer (0 if never scored): the queue and the batch go best score first. */
    static java.util.Map<Long, Integer> scores(com.dyland.jobpilot.verdict.VerdictRepository verdicts) {
        java.util.Map<Long, Integer> m = new java.util.HashMap<>();
        for (com.dyland.jobpilot.verdict.Verdict v : verdicts.findAllWithOffer()) {
            m.merge(v.getOffer().getId(), v.getFitScore(), Math::max);
        }
        return m;
    }

    /** APPROVED letters, newest per offer, ordered by the offer's best score (highest first). */
    static java.util.List<com.dyland.jobpilot.letter.Letter> byScore(java.util.List<com.dyland.jobpilot.letter.Letter> approved,
                                                                   java.util.Map<Long, Integer> scores) {
        java.util.Set<Long> seen = new java.util.HashSet<>();
        java.util.List<com.dyland.jobpilot.letter.Letter> one = new java.util.ArrayList<>();
        for (com.dyland.jobpilot.letter.Letter l : approved) {   // newest first
            if (seen.add(l.getOffer().getId())) {
                one.add(l);
            }
        }
        one.sort(java.util.Comparator.comparingInt(
                (com.dyland.jobpilot.letter.Letter l) -> scores.getOrDefault(l.getOffer().getId(), 0)).reversed());
        return one;
    }

    /** What we learned per site (17–20/12/2026). */
    static String how(Offer o) {
        String c = o.getCompany() == null ? "" : o.getCompany().toLowerCase();
        String u = o.getUrl();
        if (u.contains("linkedin.com")) {
            return "MANUAL";          // LinkedIn: never automated.
        }
        if (c.contains("sopra") && !u.contains("hellowork.com")) {
            // Sopra Steria's own site (SmartRecruiters) blocks bots. Through Hellowork it works (20/12/2026:
            // "Votre candidature est arrivée chez Sopra Steria" x3); if Hellowork sends it to SmartRecruiters,
            // the filler sees the block, stops and leaves the tab to you.
            return "MANUAL";
        }
        if (c.contains("capgemini") || c.contains("atos")) {
            return "SUCCESSFACTORS";
        }
        if (c.contains("thales")) {
            return "THALES";
        }
        if (u.contains("hellowork.com")) {
            return "HELLOWORK";       // try it; if it goes to a company site, the log says so
        }
        return "MANUAL";
    }

    /** Opens the offer in your default browser, writes the letter PDF, copies the letter text. Marks nothing. */
    @PostMapping("/manual/{offerId}")
    public Map<String, String> manual(@PathVariable Long offerId, @RequestParam(required = false) Long letterId)
            throws IOException {
        Offer offer = applications.find(offerId);
        String pdf = "";
        if (letterId != null) {
            Letter letter = letters.findByIdWithOffer(letterId)
                    .orElseThrow(() -> new IllegalArgumentException("No letter " + letterId));
            pdf = LetterPdf.write(letter, letterDir).toString();
            copyToClipboard(letter.getBody());
        }
        openInYourBrowser(offer.getUrl());
        log.info("[{}] opened in your browser ({}), letter PDF {}", offerId, offer.getCompany(), pdf);
        return Map.of("opened", offer.getUrl(), "letterPdf", pdf,
                "clipboard", letterId == null ? "" : "letter text copied: paste it where a text box asks for it");
    }

    /** macOS "open" = what a click on a link does: your normal browser, your sessions, nothing automated. */
    static void openInYourBrowser(String url) throws IOException {
        new ProcessBuilder("open", url).inheritIO().start();
    }

    private static void copyToClipboard(String text) {
        try {
            Process p = new ProcessBuilder("pbcopy").start();
            try (OutputStream out = p.getOutputStream()) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            log.info("Clipboard not available ({}): the text is in the PDF", e.getMessage());
        }
    }

    @org.springframework.web.bind.annotation.ExceptionHandler({BrowserSession.FillerBusyException.class,
            IllegalArgumentException.class})
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
    public String refused(RuntimeException e) {
        return e.getMessage();
    }
}
