package com.dyland.jobpilot.letter;

import com.dyland.jobpilot.offer.Offer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api/letters")
public class LetterController {

    private final LetterService service;
    private final LetterRepository letters;

    public LetterController(LetterService service, LetterRepository letters) {
        this.service = service;
        this.letters = letters;
    }

    /** Drafts letters for APPLY offers that have none yet. ~20-60 s per letter with the local model. */
    @PostMapping("/generate")
    public LetterReport generate(@RequestParam(defaultValue = "5") int limit) {
        return service.generateForApplyOffers(limit);
    }

    /** New letter for one offer, e.g. to regenerate or force a language: ?language=en */
    @PostMapping("/generate/{offerId}")
    public LetterDto generateOne(@PathVariable Long offerId, @RequestParam(required = false) String language) {
        LetterLanguage forced = language == null ? null : LetterLanguage.fromCode(language);
        Letter letter = service.generateFor(offerId, forced);
        return letters.findByIdWithOffer(letter.getId()).map(LetterDto::from).orElseThrow();
    }

    /** List, newest first. Optional filter: ?status=DRAFT */
    @GetMapping
    public List<LetterDto> list(@RequestParam(required = false) LetterStatus status) {
        List<Letter> result = status == null ? letters.findAllWithOffer() : letters.findByStatusWithOffer(status);
        return result.stream().map(LetterDto::from).toList();
    }

    /** Just the text, readable in the terminal: curl localhost:8080/api/letters/3/text */
    @GetMapping(value = "/{id}/text", produces = MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8")
    public String text(@PathVariable Long id) {
        return find(id).getBody();
    }

    /** Replace the text after editing it yourself. Goes back to DRAFT. */
    @PutMapping(value = "/{id}/text", consumes = MediaType.TEXT_PLAIN_VALUE)
    @Transactional
    public LetterDto edit(@PathVariable Long id, @RequestBody String body) {
        Letter letter = find(id);
        letter.edit(body);
        letters.flush();   // runs @PreUpdate now, so updatedAt in the answer is current
        return LetterDto.from(letter);
    }

    @PostMapping("/{id}/approve")
    @Transactional
    public LetterDto approve(@PathVariable Long id) {
        Letter letter = find(id);
        letter.approve();
        letters.flush();   // runs @PreUpdate now, so updatedAt in the answer is current
        return LetterDto.from(letter);
    }

    /** Call it after YOU sent the application. */
    /**
     * Approves every DRAFT letter of a NEW offer that has NO LetterLint warning. Letters with warnings stay DRAFT
     * for you to fix (PUT /{id}/text) and approve one by one. LetterLint only knows the problems seen so far:
     * a clean letter can still say something untrue, so skim them anyway.
     */
    @PostMapping("/approve-clean")
    @org.springframework.transaction.annotation.Transactional
    public java.util.Map<String, Object> approveClean() {
        List<Long> approved = new java.util.ArrayList<>();
        java.util.Map<Long, List<String>> kept = new java.util.LinkedHashMap<>();
        for (Letter l : letters.findByStatusWithOffer(LetterStatus.DRAFT)) {
            if (l.getOffer().isApplied()) {
                continue;
            }
            List<String> warnings = LetterLint.check(l.getBody());
            if (warnings.isEmpty()) {
                l.approve();
                approved.add(l.getId());
            } else {
                kept.put(l.getId(), warnings);
            }
        }
        return java.util.Map.of("approved", approved, "keptAsDraftWithWarnings", kept);
    }

    /** Writes the letter as a PDF (to attach by hand on sites JobPilot doesn't fill) and returns its path. */
    @PostMapping("/{id}/pdf")
    public java.util.Map<String, String> pdf(@PathVariable Long id,
            @org.springframework.beans.factory.annotation.Value("${jobpilot.apply.letter-dir:${user.home}/.jobpilot/letters}") String dir)
            throws java.io.IOException {
        Letter l = letters.findByIdWithOffer(id).orElseThrow(() -> new NoSuchElementException("No letter " + id));
        return java.util.Map.of("pdf", LetterPdf.write(l, java.nio.file.Path.of(dir)).toString());
    }

    /**
     * One click from the apply page (27/12/2026): the offer's latest letter, or a new one if it has none (or with
     * ?fresh=true), written as a PDF and opened on your Mac. Generating takes ~20-60 s with the local model.
     */
    @PostMapping("/for-offer/{offerId}/open")
    public java.util.Map<String, Object> openForOffer(@PathVariable Long offerId,
            @RequestParam(defaultValue = "false") boolean fresh,
            @org.springframework.beans.factory.annotation.Value("${jobpilot.apply.letter-dir:${user.home}/.jobpilot/letters}") String dir)
            throws java.io.IOException {
        List<Letter> existing = letters.findByOfferIdWithOffer(offerId);
        boolean generated = fresh || existing.isEmpty();
        Long letterId = generated ? service.generateFor(offerId, null).getId() : existing.get(0).getId();
        Letter l = find(letterId);
        java.nio.file.Path pdf = LetterPdf.write(l, java.nio.file.Path.of(dir));
        try {
            new ProcessBuilder("open", pdf.toString()).inheritIO().start();   // macOS: opens it in Preview
        } catch (java.io.IOException e) {
            // not on a Mac: the path is in the answer
        }
        java.util.Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("letterId", l.getId());
        r.put("generated", generated);
        r.put("status", l.getStatus());
        r.put("warnings", LetterLint.check(l.getBody()));
        r.put("pdf", pdf.toString());
        return r;
    }

    @PostMapping("/{id}/sent")
    @Transactional
    public LetterDto sent(@PathVariable Long id) {
        Letter letter = find(id);
        letter.markSent();
        letters.flush();   // runs @PreUpdate now, so updatedAt in the answer is current
        return LetterDto.from(letter);
    }

    private Letter find(Long id) {
        return letters.findByIdWithOffer(id).orElseThrow(() -> new NoSuchElementException("No letter " + id));
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }

    @ExceptionHandler({IllegalStateException.class, IllegalArgumentException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String badRequest(RuntimeException e) {
        return e.getMessage();
    }

    public record LetterDto(Long id, Long offerId, String offerTitle, String company, String offerUrl,
                            String language, LetterStatus status, List<String> warnings, String body, String model,
                            Long durationMs, Instant createdAt, Instant updatedAt) {
        static LetterDto from(Letter l) {
            Offer o = l.getOffer();
            // Recomputed on every read: if you edit the text by hand, the warnings follow.
            return new LetterDto(l.getId(), o.getId(), o.getTitle(), o.getCompany(), o.getUrl(),
                    l.getLanguage().code(), l.getStatus(), LetterLint.check(l.getBody()), l.getBody(),
                    l.getModelUsed(), l.getDurationMs(), l.getCreatedAt(), l.getUpdatedAt());
        }
    }
}
