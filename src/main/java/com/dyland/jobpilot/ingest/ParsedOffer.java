package com.dyland.jobpilot.ingest;

import com.dyland.jobpilot.offer.ContractType;

/** An offer extracted from an alert email, not yet filtered or stored. */
public record ParsedOffer(
        OfferSource source,
        String title,
        String company,
        String location,
        ContractType contract,
        String url,
        String rawText) {
}
