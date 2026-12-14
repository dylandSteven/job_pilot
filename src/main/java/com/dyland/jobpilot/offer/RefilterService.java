package com.dyland.jobpilot.offer;

import com.dyland.jobpilot.filter.FilterResult;
import com.dyland.jobpilot.filter.RuleFilter;
import com.dyland.jobpilot.ingest.ParsedOffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Re-applies the current rules.yaml to every stored offer. Replaces reset-db.sh after a rules change:
 * offers, verdicts and letters are kept, only filter_passed / filter_reasons are updated.
 *
 * <p>Offers that now pass and have no verdict get scored on the next POST /api/score/run.
 * Offers that now fail keep their old verdict, but scoring and letters ignore them.
 */
@Service
public class RefilterService {

    private static final Logger log = LoggerFactory.getLogger(RefilterService.class);

    private final OfferRepository offers;
    private final RuleFilter ruleFilter;

    public RefilterService(OfferRepository offers, RuleFilter ruleFilter) {
        this.offers = offers;
        this.ruleFilter = ruleFilter;
    }

    /** One transaction is fine here: no model calls, a few hundred rows take well under a second. */
    @Transactional
    public RefilterReport refilter() {
        int checked = 0, nowPassing = 0, nowRejected = 0, reasonsChanged = 0;
        for (Offer offer : offers.findAll()) {
            checked++;
            boolean before = offer.isFilterPassed();
            FilterResult result = ruleFilter.evaluate(new ParsedOffer(offer.getSource(), offer.getTitle(),
                    offer.getCompany(), offer.getLocation(), offer.getContract(), offer.getUrl(), offer.getRawText()));
            if (offer.applyFilterResult(result.passed(), result.reasonsAsText())) {
                if (!before && result.passed()) {
                    nowPassing++;
                    log.info("[{}] now passes: {} - {}", offer.getId(), offer.getTitle(), offer.getCompany());
                } else if (before && !result.passed()) {
                    nowRejected++;
                    log.info("[{}] now rejected: {} - {} ({})", offer.getId(), offer.getTitle(),
                            offer.getCompany(), result.reasonsAsText());
                } else {
                    reasonsChanged++;
                }
            }
        }
        // No save() needed: the offers are managed inside this transaction, changes are written at commit.
        RefilterReport report = new RefilterReport(checked, nowPassing, nowRejected, reasonsChanged);
        log.info("Refilter finished: {}", report);
        return report;
    }

    public record RefilterReport(int checked, int nowPassing, int nowRejected, int reasonsChanged) {
    }
}
