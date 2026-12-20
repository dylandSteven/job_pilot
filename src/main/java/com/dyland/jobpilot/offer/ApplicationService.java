package com.dyland.jobpilot.offer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * Stage 6: application status. Marks offers APPLIED (by you, or by a form filler on the thank-you page)
 * and finds applications you already sent for the same job seen in another alert (LinkedIn + Hellowork...).
 */
@Service
public class ApplicationService {

    private static final Logger log = LoggerFactory.getLogger(ApplicationService.class);

    private final OfferRepository offers;
    private final Clock clock;

    public ApplicationService(OfferRepository offers, Optional<Clock> clock) {
        this.offers = offers;
        this.clock = clock.orElse(Clock.systemUTC());
    }

    @Transactional
    public Offer markApplied(Long offerId, String ref, String note) {
        Offer offer = find(offerId);
        offer.markApplied(Instant.now(clock), ref, note);
        log.info("[{}] marked {}: {} - {}{}", offerId, offer.getApplicationStatus(), offer.getTitle(),
                offer.getCompany(), ref == null ? "" : " (ref " + ref + ")");
        return offer;
    }

    @Transactional
    public Offer changeStatus(Long offerId, ApplicationStatus status, String note) {
        Offer offer = find(offerId);
        offer.changeStatus(status, Instant.now(clock), note);
        log.info("[{}] status -> {}: {} - {}", offerId, status, offer.getTitle(), offer.getCompany());
        return offer;
    }

    @Transactional(readOnly = true)
    public List<Offer> applied() {
        return offers.findByApplicationStatusNotOrderByAppliedAtDesc(ApplicationStatus.NEW);
    }

    /** Applications already sent to the same company for (almost) the same title, other offers only. */
    @Transactional(readOnly = true)
    public List<Offer> sameJobAlreadyApplied(Offer offer) {
        if (offer.getCompany() == null || offer.getCompany().isBlank()) {
            return List.of();
        }
        String title = normalizeTitle(offer.getTitle());
        return offers.findByApplicationStatusNotAndCompanyIgnoreCase(ApplicationStatus.NEW, offer.getCompany().trim())
                .stream()
                .filter(o -> !o.getId().equals(offer.getId()))
                .filter(o -> o.getApplicationStatus() != ApplicationStatus.EXPIRED)   // taken down, not applied
                .filter(o -> normalizeTitle(o.getTitle()).equals(title))
                .toList();
    }

    public Offer find(Long offerId) {
        return offers.findById(offerId).orElseThrow(() -> new NoSuchElementException("No offer " + offerId));
    }

    /** "Stage - Développeur Java (H/F)" and "Développeur Java F/H" give the same key. */
    static String normalizeTitle(String title) {
        if (title == null) {
            return "";
        }
        String s = Normalizer.normalize(title, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
        s = s.replaceAll("\\b(h\\s*/\\s*f\\s*/\\s*x|h\\s*/\\s*f|f\\s*/\\s*h|m\\s*/\\s*f|f\\s*/\\s*m)\\b", " ");
        s = s.replaceAll("\\b(stage|stagiaire|internship|intern|alternance|cdi|cdd)\\b", " ");
        return s.replaceAll("[^a-z0-9]+", " ").trim();
    }
}
