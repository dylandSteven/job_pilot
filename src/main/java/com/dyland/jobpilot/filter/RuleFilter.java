package com.dyland.jobpilot.filter;

import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.offer.ContractType;

import java.util.ArrayList;
import java.util.List;

/**
 * Stage 2: cheap, deterministic filter. Rejects only on positive evidence;
 * an offer with unknown contract or location passes and is left to the scorer.
 */
public class RuleFilter {

    private final FilterRules rules;

    public RuleFilter(FilterRules rules) {
        this.rules = rules;
    }

    public FilterResult evaluate(ParsedOffer offer) {
        List<String> rejections = new ArrayList<>();

        String title = TextNormalizer.normalize(offer.title());
        String company = TextNormalizer.normalize(offer.company());
        String allText = TextNormalizer.normalize(String.join(" ",
                nz(offer.title()), nz(offer.company()), nz(offer.location()), nz(offer.rawText())));

        for (String blocked : rules.blockedCompanies()) {
            if (TextNormalizer.containsTerm(company, blocked) || TextNormalizer.containsTerm(allText, blocked)) {
                rejections.add("blocked company: " + blocked);
            }
        }

        for (String kw : rules.excludeKeywords()) {
            if (TextNormalizer.containsTerm(allText, kw)) {
                rejections.add("excluded keyword: " + kw);
            }
        }

        if (!rules.includeKeywords().isEmpty()) {
            boolean anyInclude = rules.includeKeywords().stream()
                    .anyMatch(kw -> TextNormalizer.containsTerm(title, kw) || TextNormalizer.containsTerm(allText, kw));
            if (!anyInclude) {
                rejections.add("no include keyword matched");
            }
        }

        ContractType contract = offer.contract();
        if (contract != null && contract != ContractType.UNKNOWN
                && !rules.allowedContracts().isEmpty()
                && !rules.allowedContracts().contains(contract)) {
            rejections.add("contract not allowed: " + contract);
        }

        String location = TextNormalizer.normalize(offer.location());
        if (!location.isEmpty() && !rules.allowedLocations().isEmpty()) {
            boolean locationOk = rules.allowedLocations().stream()
                    .anyMatch(loc -> TextNormalizer.containsTerm(location, loc));
            if (!locationOk) {
                rejections.add("location not allowed: " + offer.location());
            }
        }

        if (rejections.isEmpty()) {
            return new FilterResult(true, List.of("passed rule filter"));
        }
        return new FilterResult(false, rejections);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
