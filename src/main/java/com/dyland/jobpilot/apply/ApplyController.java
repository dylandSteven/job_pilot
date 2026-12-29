package com.dyland.jobpilot.apply;

import com.dyland.jobpilot.offer.ApplicationService;
import com.dyland.jobpilot.offer.Offer;
import com.dyland.jobpilot.offer.OfferRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** Stage 5: assisted applying. Opens pages in the JobPilot browser; you always click Submit yourself. */
@RestController
@RequestMapping("/api/apply")
public class ApplyController {

    private final BrowserSession browser;
    private final OfferRepository offers;
    private final ThalesFormFiller thales;
    private final ApplicationService applications;
    private final SuccessFactorsFormFiller atos;
    private final HelloworkFormFiller hellowork;
    private final com.dyland.jobpilot.letter.LetterRepository letters;
    private final AiFormFiller ai;

    public ApplyController(BrowserSession browser, OfferRepository offers, ThalesFormFiller thales,
                           ApplicationService applications, SuccessFactorsFormFiller atos, HelloworkFormFiller hellowork,
                           com.dyland.jobpilot.letter.LetterRepository letters, AiFormFiller ai) {
        this.ai = ai;
        this.browser = browser;
        this.offers = offers;
        this.thales = thales;
        this.applications = applications;
        this.atos = atos;
        this.hellowork = hellowork;
        this.letters = letters;
    }

    /**
     * Batch: fills the forms of up to {@code limit} offers in tabs, best letters first, then you review and
     * click Postuler in each tab. Takes offers that are NEW, passed the filter, have an APPROVED letter,
     * aren't the same job as one you applied to, and whose company uses SuccessFactors (companies=...).
     */
    @PostMapping("/successfactors/batch")
    public Map<String, Object> successFactorsBatch(@RequestParam(defaultValue = "5") int limit,
                                                   @RequestParam(defaultValue = "capgemini,atos") String companies) {
        List<String> names = java.util.Arrays.stream(companies.toLowerCase().split(",")).map(String::strip).toList();
        List<SuccessFactorsFormFiller.Job> jobs = new java.util.ArrayList<>();
        List<String> skipped = new java.util.ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (com.dyland.jobpilot.letter.Letter l : letters.findByStatusWithOffer(com.dyland.jobpilot.letter.LetterStatus.APPROVED)) {
            Offer o = l.getOffer();
            String company = o.getCompany() == null ? "" : o.getCompany().toLowerCase();
            if (jobs.size() >= limit || !seen.add(o.getId()) || o.isApplied() || !o.isFilterPassed()
                    || names.stream().noneMatch(company::contains)) {
                continue;
            }
            if (!applications.sameJobAlreadyApplied(o).isEmpty()) {
                skipped.add(o.getId() + " (same job already applied)");
                continue;
            }
            if (o.getUrl().contains("linkedin.com")) {
                skipped.add(o.getId() + " (LinkedIn offer: open it yourself)");
                continue;
            }
            boolean internship = o.getContract() == com.dyland.jobpilot.offer.ContractType.STAGE
                    || o.getTitle().toLowerCase().matches(".*\\b(stage|stagiaire|intern|internship)\\b.*");
            String source = o.getSource().name().replace("_ALERT", "").toLowerCase();
            jobs.add(atos.prepare(o.getUrl(), source, o.getId(), l.getId(), internship));
        }
        if (jobs.isEmpty()) {
            return Map.of("status", "nothing to fill: no NEW offer with an APPROVED letter for " + names, "skipped", skipped);
        }
        atos.startBatch(jobs);
        return Map.of("status", "filling " + jobs.size() + " forms in tabs; when the log says 'forms ready', review each "
                + "tab and click Postuler", "offers", jobs.stream().map(SuccessFactorsFormFiller.Job::offerId).toList(),
                "skipped", skipped);
    }

    /** Fills the Hellowork form of a stored Hellowork offer; you tick the CGU box and click Continuer. */
    @PostMapping("/hellowork")
    public Map<String, String> hellowork(@RequestParam Long offerId, @RequestParam(required = false) Long letterId,
                                         @RequestParam(defaultValue = "false") boolean force) {
        Offer offer = applications.find(offerId);
        checkNotApplied(offer, force);
        hellowork.start(offer.getUrl(), offerId, letterId);
        return Map.of("status", "filling started: check, tick the CGU box if shown, click 'Continuer ma candidature' yourself");
    }

    /**
     * Fills an Atos application (jobs.atos.net) up to the last page; you log in, fill the salary and click Postuler.
     * source = where you found it (hellowork, indeed, linkedin, atos). Default: the stored offer's source.
     */
    @PostMapping({"/atos", "/successfactors"})
    public Map<String, String> atos(@RequestParam(required = false) String url,
                                    @RequestParam(required = false) String source,
                                    @RequestParam(required = false) Long offerId,
                                    @RequestParam(required = false) Long letterId,
                                    @RequestParam(defaultValue = "false") boolean force) {
        String src = source;
        String target = url;
        boolean internship = false;
        if (offerId != null) {
            Offer offer = applications.find(offerId);
            checkNotApplied(offer, force);
            if (src == null) {
                src = offer.getSource().name().replace("_ALERT", "").toLowerCase();
            }
            if (target == null) {
                target = offer.getUrl();   // the alert's page (Indeed, Hellowork...): you click through to Atos
            }
            internship = offer.getContract() == com.dyland.jobpilot.offer.ContractType.STAGE
                    || offer.getTitle().toLowerCase().matches(".*\\b(stage|stagiaire|intern|internship)\\b.*");
        }
        if (target == null) {
            throw new IllegalArgumentException("Give offerId (stored offer) or url (a jobs.atos.net page)");
        }
        refuseLinkedIn(target);
        atos.start(target, src == null ? "atos" : src, offerId, letterId, internship);
        return Map.of("status", "filling started: log in if asked, fill the salary, check, then click Postuler yourself");
    }

    /**
     * 27/12/2026: AI filler for any other site. url = the company's application page (default: the stored offer's
     * URL). Fills what it can from profile.yaml, outlines what's left, never submits.
     */
    @PostMapping("/ai")
    public Map<String, String> aiFill(@RequestParam(required = false) String url,
                                      @RequestParam(required = false) Long offerId,
                                      @RequestParam(required = false) Long letterId,
                                      @RequestParam(defaultValue = "false") boolean force) {
        String target = url;
        String title = null;
        String company = null;
        boolean internship = false;
        if (offerId != null) {
            Offer offer = applications.find(offerId);
            checkNotApplied(offer, force);
            if (target == null) {
                target = offer.getUrl();
            }
            title = offer.getTitle();
            company = offer.getCompany();
            internship = offer.getContract() == com.dyland.jobpilot.offer.ContractType.STAGE
                    || offer.getTitle().toLowerCase().matches(".*\\b(stage|stagiaire|intern|internship)\\b.*");
        }
        if (target == null) {
            throw new IllegalArgumentException("Give url (the company's application page) or offerId");
        }
        String foundOn = null;
        if (offerId != null) {
            foundOn = switch (String.valueOf(applications.find(offerId).getSource())) {
                case "LINKEDIN_ALERT" -> "LinkedIn";
                case "HELLOWORK" -> "Hellowork";
                case "INDEED" -> "Indeed";
                case "JOOBLE" -> "Jooble";
                case "WELCOME_TO_THE_JUNGLE" -> "Welcome to the Jungle";
                case "COMPUTRABAJO" -> "Computrabajo";
                default -> null;
            };
        }
        ai.start(target, offerId, letterId, title, company, internship, foundOn);
        return Map.of("status", "AI filling started: check every field (red = left for you), tick consents, submit yourself");
    }

    /**
     * Fills a Thales application up to the review page. url = the offer page on careers.thalesgroup.com.
     * source = what to answer in "Source" (indeed, linkedin...). Returns at once; watch the browser.
     */
    @PostMapping("/thales")
    public Map<String, String> thales(@RequestParam String url, @RequestParam(defaultValue = "linkedin") String source,
                                      @RequestParam(required = false) Long offerId,
                                      @RequestParam(defaultValue = "false") boolean force) {
        if (offerId != null) {
            checkNotApplied(applications.find(offerId), force);
        }
        thales.start(url, source, offerId);
        return Map.of("status", "filling started: watch the browser, then check and click Submit yourself"
                + (offerId == null ? "" : ". Offer " + offerId + " is marked APPLIED when the thank-you page appears"));
    }

    /** Opens any URL, e.g. to log in once: POST /api/apply/open?url=https://careers.thalesgroup.com */
    @PostMapping("/open")
    public Map<String, String> open(@RequestParam String url) {
        refuseLinkedIn(url);
        return Map.of("opened", browser.open(url));
    }

    /** Opens the page of a stored offer. */
    @PostMapping("/open/{offerId}")
    public Map<String, String> openOffer(@PathVariable Long offerId, @RequestParam(defaultValue = "false") boolean force) {
        Offer offer = offers.findById(offerId).orElseThrow(() -> new NoSuchElementException("No offer " + offerId));
        checkNotApplied(offer, force);
        refuseLinkedIn(offer.getUrl());
        return Map.of("opened", browser.open(offer.getUrl()));
    }

    /**
     * Guardrail (plan): no LinkedIn automation. A LinkedIn offer is never opened in the JobPilot browser:
     * open it in your own browser, follow "Apply" to the company's site, and pass THAT address as url=.
     */
    static void refuseLinkedIn(String url) {
        if (url != null && url.contains("linkedin.com")) {
            // Not automated, but not a dead end either: open it in YOUR normal browser (like clicking the link).
            try {
                ManualApplyController.openInYourBrowser(url);
            } catch (java.io.IOException e) {
                // shown in the message below
            }
            throw new LinkedInOfferException("LinkedIn offer: opened in YOUR browser (JobPilot never automates LinkedIn): "
                    + url + "\nClick Apply there. If it sends you to Capgemini/Atos (SuccessFactors), run the filler with "
                    + "url=<that page's address>; otherwise apply there and click 'Applied ✓' on http://localhost:8080/apply.html");
        }
    }

    static class LinkedInOfferException extends RuntimeException {
        LinkedInOfferException(String message) {
            super(message);
        }
    }

    @ExceptionHandler(LinkedInOfferException.class)
    @ResponseStatus(HttpStatus.OK)
    public String linkedIn(LinkedInOfferException e) {
        return e.getMessage() + "\n";
    }

    /** Refuses to open an offer you already applied to (also the same job seen in another alert). */
    private void checkNotApplied(Offer offer, boolean force) {
        if (force) {
            return;
        }
        if (offer.isApplied()) {
            throw new AlreadyAppliedException("Offer " + offer.getId() + " is " + offer.getApplicationStatus()
                    + " since " + offer.getAppliedAt() + ". Add &force=true to open it anyway.");
        }
        List<Offer> same = applications.sameJobAlreadyApplied(offer);
        if (!same.isEmpty()) {
            Offer o = same.get(0);
            throw new AlreadyAppliedException("Looks like the same job as offer " + o.getId() + " (" + o.getTitle()
                    + ", " + o.getSource() + "), " + o.getApplicationStatus() + " since " + o.getAppliedAt()
                    + ". Add &force=true if it's a different job.");
        }
    }

    @ExceptionHandler(BrowserSession.FillerBusyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public String busy(BrowserSession.FillerBusyException e) {
        return e.getMessage();
    }

    static class AlreadyAppliedException extends RuntimeException {
        AlreadyAppliedException(String message) {
            super(message);
        }
    }

    @ExceptionHandler(AlreadyAppliedException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public String alreadyApplied(AlreadyAppliedException e) {
        return e.getMessage();
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String badRequest(IllegalArgumentException e) {
        return e.getMessage();
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public String browserError(IllegalStateException e) {
        return e.getMessage();
    }
}
