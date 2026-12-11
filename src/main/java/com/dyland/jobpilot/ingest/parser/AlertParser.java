package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.ingest.RawEmail;

import java.util.List;

/** Turns one job-alert email from a given board into offers. */
public interface AlertParser {

    OfferSource source();

    boolean supports(RawEmail email);

    List<ParsedOffer> parse(RawEmail email);
}
