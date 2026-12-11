package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Component
public class JoobleAlertParser extends LinkCardAlertParser {

    // jooble.org/desc/<id>, /away/<id>, /jdp/<id>
    private static final Pattern JOB_LINK = Pattern.compile(
            "jooble\\.[a-z.]+/(?:desc|away|jdp)/", Pattern.CASE_INSENSITIVE);

    private static final Pattern JOB_ID = Pattern.compile("/(?:desc|away|jdp)/(-?\\d+)");

    @Override
    public OfferSource source() {
        return OfferSource.JOOBLE;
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
        return List.of("jooble");
    }
}
