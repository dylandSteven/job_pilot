package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.ingest.RawEmail;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/**
 * LinkedIn job-alert emails (we read the emails, we never scrape linkedin.com).
 *
 * <p>Job links look like linkedin.com/comm/jobs/view/1234567890/?trackingId=...
 * Footer links (search, settings, unsubscribe) don't contain /jobs/view/, so they are ignored.
 * Verify this against a real dump (jobpilot.gmail.dump-dir) and adjust if LinkedIn changed it.
 */
@Component
public class LinkedInAlertParser extends LinkCardAlertParser {

    private static final Pattern JOB_LINK = Pattern.compile(
            "linkedin\\.com/(?:comm/)?jobs/view/\\d+", Pattern.CASE_INSENSITIVE);

    private static final Pattern JOB_ID = Pattern.compile("/jobs/view/(\\d+)");

    /** LinkedIn often prints "Company · City, Region, Country (On-site)" on one line. */
    private static final Pattern DOT_SEPARATOR = Pattern.compile("\\s*[·•]\\s*");

    @Override
    public OfferSource source() {
        return OfferSource.LINKEDIN_ALERT;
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
    public boolean supports(RawEmail email) {
        // jobs-noreply@linkedin.com also sends "your application was sent to X" and "apply now to <saved job>":
        // those are about jobs you already handle, not new offers (27/12/2026).
        String subject = email.subject() == null ? "" : email.subject().toLowerCase(java.util.Locale.ROOT);
        if (subject.contains("application was sent") || subject.contains("apply now to")
                || subject.contains("candidature a été envoyée")) {
            return false;
        }
        return super.supports(email);
    }

    @Override
    protected List<String> senderMarkers() {
        // Only the job-alert senders: other LinkedIn notifications (messages, invitations) are not offers.
        return List.of("jobalerts-noreply@linkedin.com", "jobs-noreply@linkedin.com");
    }

    @Override
    public List<ParsedOffer> parse(RawEmail email) {
        return super.parse(email).stream().map(LinkedInAlertParser::splitCompanyAndLocation).toList();
    }

    /** Turns company="Airbus · Toulouse, Occitanie, France" into company="Airbus", location="Toulouse, ...". */
    static ParsedOffer splitCompanyAndLocation(ParsedOffer o) {
        String combined = o.location() != null && DOT_SEPARATOR.matcher(o.location()).find() ? o.location()
                : o.company() != null && DOT_SEPARATOR.matcher(o.company()).find() ? o.company()
                : null;
        if (combined == null) {
            return o;
        }
        String[] parts = DOT_SEPARATOR.split(combined, 2);
        String company = parts[0].trim();
        String location = parts.length > 1 ? parts[1].trim() : o.location();
        return new ParsedOffer(o.source(), o.title(), company, location, o.contract(), o.url(), o.rawText());
    }
}
