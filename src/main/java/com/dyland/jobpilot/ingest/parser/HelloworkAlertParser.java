package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Component
public class HelloworkAlertParser extends LinkCardAlertParser {

    // Job pages look like hellowork.com/fr-fr/emplois/12345678.html; alerts may wrap them in a tracking host.
    private static final Pattern JOB_LINK = Pattern.compile(
            "hellowork\\.com/[a-z-]+/(?:emplois|offres?|jobs?)/\\d+|hellowork\\.com/.*[?&]offerid=|(?:click|track|t)\\.[a-z.]*hellowork",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern JOB_ID = Pattern.compile("(?:/(?:emplois|offres?|jobs?)/|[?&]offerid=)(\\d+)");

    @Override
    public OfferSource source() {
        return OfferSource.HELLOWORK;
    }

    @Override
    protected Pattern jobLinkPattern() {
        return JOB_LINK;
    }

    @Override
    protected Pattern jobIdPattern() {
        return JOB_ID;
    }

    @Override
    protected List<String> senderMarkers() {
        return List.of("hellowork");
    }
}
