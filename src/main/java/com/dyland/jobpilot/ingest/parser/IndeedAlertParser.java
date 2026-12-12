package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Indeed alerts and "match" emails. Real emails wrap every link (jobs, feedback buttons, footer)
 * in cts.indeed.com tracking links, so the regex alone cannot tell them apart: we decode them
 * with {@link IndeedLinkDecoder} and keep only clickType "viewjob".
 * Plain links (viewjob?jk=..., rc/clk?jk=...) still work through the regex defaults.
 */
@Component
public class IndeedAlertParser extends LinkCardAlertParser {

    // Plain job links only. cts.indeed.com links are handled by decoding, not by regex.
    private static final Pattern JOB_LINK = Pattern.compile(
            "indeed\\.[a-z.]+/(?:viewjob|rc/clk|pagead/clk|m/viewjob|applystart)|[?&]jk=[0-9a-f]+",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern JOB_ID = Pattern.compile("[?&]jk=([0-9a-fA-F]+)");

    @Override
    public OfferSource source() {
        return OfferSource.INDEED;
    }

    @Override
    protected boolean isJobLink(String href) {
        if (IndeedLinkDecoder.isTrackingLink(href)) {
            return IndeedLinkDecoder.decode(href).map(IndeedLinkDecoder.DecodedLink::isJob).orElse(false);
        }
        return super.isJobLink(href);
    }

    @Override
    protected String jobKey(String href) {
        Optional<String> jobId = IndeedLinkDecoder.decode(href).map(IndeedLinkDecoder.DecodedLink::jobId);
        return jobId.isPresent() ? "indeed-" + jobId.get() : super.jobKey(href);
    }

    @Override
    protected String offerUrl(String href) {
        // The real destination, not the opaque tracking link. Kept as is: its parameters are needed.
        return IndeedLinkDecoder.decode(href)
                .map(IndeedLinkDecoder.DecodedLink::url)
                .orElseGet(() -> super.offerUrl(href));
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
