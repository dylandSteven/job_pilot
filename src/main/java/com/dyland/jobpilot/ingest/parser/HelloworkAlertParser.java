package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Hellowork "X nouvelles offres correspondent à votre profil" emails (notification@emails.hellowork.com).
 *
 * <p>Every link is a tracking link whose real URL is Base64-encoded ({@link HelloworkLinkDecoder}),
 * so the job links are recognised after decoding: title link and "Voir l'offre" button of one card
 * decode to the same offer id. Cards: title, company, then tags ("Labège - 31", "CDI", salary).
 * Other Hellowork emails ("1 recruteur a consulté votre CV") contain no offer and give 0 offers.
 */
@Component
public class HelloworkAlertParser extends LinkCardAlertParser {

    // Plain links (older templates / tests): hellowork.com/fr-fr/emplois/12345678.html
    private static final Pattern JOB_LINK = Pattern.compile(
            "hellowork\\.com/[a-z-]+/(?:emplois|offres?|jobs?)/\\d+|hellowork\\.com/.*[?&]offerid=",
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

    @Override
    protected boolean isJobLink(String href) {
        return HelloworkLinkDecoder.offerId(href).isPresent() || super.isJobLink(href);
    }

    @Override
    protected String jobKey(String href) {
        Optional<String> id = HelloworkLinkDecoder.offerId(href);
        return id.map(i -> "hellowork-" + i).orElseGet(() -> super.jobKey(href));
    }

    /** Clean offer URL, rebuilt from the id: the tracking link contains your email address. */
    @Override
    protected String offerUrl(String href) {
        Optional<String> id = HelloworkLinkDecoder.offerId(href);
        return id.map(i -> "https://www.hellowork.com/fr-fr/emplois/" + i + ".html").orElseGet(() -> super.offerUrl(href));
    }
}
