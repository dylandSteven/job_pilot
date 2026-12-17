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

    public ApplyController(BrowserSession browser, OfferRepository offers, ThalesFormFiller thales,
                           ApplicationService applications, SuccessFactorsFormFiller atos, HelloworkFormFiller hellowork) {
        this.browser = browser;
        this.offers = offers;
        this.thales = thales;
        this.applications = applications;
        this.atos = atos;
        this.hellowork = hellowork;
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
        atos.start(target, src == null ? "atos" : src, offerId, letterId, internship);
        return Map.of("status", "filling started: log in if asked, fill the salary, check, then click Postuler yourself");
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
        return Map.of("opened", browser.open(url));
    }

    /** Opens the page of a stored offer. */
    @PostMapping("/open/{offerId}")
    public Map<String, String> openOffer(@PathVariable Long offerId, @RequestParam(defaultValue = "false") boolean force) {
        Offer offer = offers.findById(offerId).orElseThrow(() -> new NoSuchElementException("No offer " + offerId));
        checkNotApplied(offer, force);
        return Map.of("opened", browser.open(offer.getUrl()));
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
