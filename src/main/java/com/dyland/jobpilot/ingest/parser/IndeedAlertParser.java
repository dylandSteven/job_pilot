package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Component
public class IndeedAlertParser extends LinkCardAlertParser {

    // viewjob?jk=..., rc/clk?jk=..., pagead/clk, and the cts/click tracking hosts used in alert emails.
    private static final Pattern JOB_LINK = Pattern.compile(
            "indeed\\.[a-z.]+/(?:viewjob|rc/clk|pagead/clk|m/viewjob|applystart)|[?&]jk=[0-9a-f]+|(?:cts|click)\\.indeed\\.com",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern JOB_ID = Pattern.compile("[?&]jk=([0-9a-fA-F]+)");

    @Override
    public OfferSource source() {
        return OfferSource.INDEED;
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
        return List.of("indeed.com", "indeed.fr", "indeedemail.com");
    }
}
