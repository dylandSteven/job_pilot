package com.dyland.jobpilot.apply;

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

import java.util.Map;
import java.util.NoSuchElementException;

/** Stage 5: assisted applying. Opens pages in the JobPilot browser; you always click Submit yourself. */
@RestController
@RequestMapping("/api/apply")
public class ApplyController {

    private final BrowserSession browser;
    private final OfferRepository offers;
    private final ThalesFormFiller thales;

    public ApplyController(BrowserSession browser, OfferRepository offers, ThalesFormFiller thales) {
        this.browser = browser;
        this.offers = offers;
        this.thales = thales;
    }

    /**
     * Fills a Thales application up to the review page. url = the offer page on careers.thalesgroup.com.
     * source = what to answer in "Source" (indeed, linkedin...). Returns at once; watch the browser.
     */
    @PostMapping("/thales")
    public Map<String, String> thales(@RequestParam String url, @RequestParam(defaultValue = "linkedin") String source) {
        thales.start(url, source);
        return Map.of("status", "filling started: watch the browser, then check and click Submit yourself");
    }

    /** Opens any URL, e.g. to log in once: POST /api/apply/open?url=https://careers.thalesgroup.com */
    @PostMapping("/open")
    public Map<String, String> open(@RequestParam String url) {
        return Map.of("opened", browser.open(url));
    }

    /** Opens the page of a stored offer. */
    @PostMapping("/open/{offerId}")
    public Map<String, String> openOffer(@PathVariable Long offerId) {
        Offer offer = offers.findById(offerId).orElseThrow(() -> new NoSuchElementException("No offer " + offerId));
        return Map.of("opened", browser.open(offer.getUrl()));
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
