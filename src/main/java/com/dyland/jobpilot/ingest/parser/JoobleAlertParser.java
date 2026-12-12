package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.ingest.RawEmail;
import com.dyland.jobpilot.offer.ContractDetector;
import com.dyland.jobpilot.offer.ContractType;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Jooble sends two kinds of emails:
 * <ul>
 * <li><b>Card digest</b> ("X recherche Y et 13 autres nouveaux emplois",
 * letterType=8): every job is an
 * {@code <a id="job-card-link">} wrapping an optional "⚡️ Candidature en 1
 * clic" badge, the title in
 * {@code 
 * 
<h2>}, {@code 
 * 
<p id="company-name">
 * <strong>Company</strong> • <span>City</span>
 * 
</p>
 * } and tag pills
 * ("✅ Stage", "💼 Septembre"...). Parsed here with those stable ids, no
 * guessing.</li>
 * <li><b>Daily summary</b> (letterType=1): only "15 nouvelles offres" and a
 * button to the website.
 * It contains no job at all, so it yields zero offers. That's expected.</li>
 * </ul>
 * Older templates without the ids fall back to the generic card strategy.
 *
 * <p>
 * Security: Jooble links carry a {@code token} that logs anyone into the
 * account
 * ("Ce lien donne accès à votre compte sans mot de passe"). Stored URLs keep
 * only the job id.
 */
@Component
public class JoobleAlertParser extends LinkCardAlertParser {

    // jooble.org/desc/<id>, /away/<id>, /jdp/<id>, /redir/jdp?uid=<id>
    private static final Pattern JOB_LINK = Pattern.compile(
            "jooble\\.[a-z.]+/(?:desc/|away/|jdp/|redir/jdp\\?)", Pattern.CASE_INSENSITIVE);

    private static final Pattern JOB_ID = Pattern.compile("/(?:desc|away|jdp)/(-?\\d+)|[?&]uid=(-?\\d+)");

    private static final Pattern HOST = Pattern.compile("^(https?://[^/]*jooble\\.[a-z.]+)", Pattern.CASE_INSENSITIVE);

    private static final String DEFAULT_HOST = "https://fr.jooble.org";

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

    @Override
    protected String jobKey(String href) {
        Matcher m = JOB_ID.matcher(href);
        if (!m.find()) {
            return super.jobKey(href);
        }
        return m.group(1) != null ? "jooble-away-" + m.group(1) : "jooble-uid-" + m.group(2);
    }

    /**
     * Rebuilds the job URL from its id, dropping the login token and tracking
     * params.
     */
    @Override
    protected String offerUrl(String href) {
        Matcher host = HOST.matcher(href);
        String base = host.find() ? host.group(1) : DEFAULT_HOST;
        Matcher m = JOB_ID.matcher(href);
        if (!m.find()) {
            return super.offerUrl(href);
        }
        return m.group(1) != null
                ? base + "/away/" + m.group(1)
                : base + "/redir/jdp?uid=" + m.group(2);
    }

    @Override
    public List<ParsedOffer> parse(RawEmail email) {
        if (email.html() == null || email.html().isBlank()) {
            return List.of();
        }
        Document doc = Jsoup.parse(email.html());
        List<Element> cards = doc.select("a#job-card-link[href]");
        if (cards.isEmpty()) {
            return super.parse(email);
        }

        Map<String, ParsedOffer> offers = new LinkedHashMap<>();
        for (Element card : cards) {
            ParsedOffer offer = toOffer(card);
            if (offer != null) {
                offers.putIfAbsent(jobKey(card.attr("href")), offer);
            }
        }
        return new ArrayList<>(offers.values());
    }

    private ParsedOffer toOffer(Element card) {
        Element h2 = card.selectFirst("h2");
        String title = h2 == null ? null : clean(h2.text());
        if (title == null || title.isEmpty()) {
            return null;
        }

        String company = null;
        String location = null;
        Element companyLine = card.selectFirst("#company-name");
        if (companyLine != null) {
            Element strong = companyLine.selectFirst("strong");
            company = strong == null ? null : emptyToNull(clean(strong.text()));
            // The location is the last <span> that isn't the "•" separator.
            for (Element span : companyLine.select("span")) {
                String text = clean(span.text());
                if (!text.isEmpty() && !text.equals("•") && !text.matches("\\d+\\s*min")) {
                    location = text;
                }
            }
        }

        // Pills under the company line: "Stage", "Alternance", "Septembre", "2
        // semaines"...
        // The badge above the title ("Candidature en 1 clic") is not a tag of the job,
        // skip it.
        List<String> tags = new ArrayList<>();
        for (Element tag : card.select("span.tag")) {
            if (h2 != null && isBeforeTitle(tag, h2)) {
                continue;
            }
            String text = clean(tag.text()).replaceFirst("^[^\\p{L}\\p{N}]+", "").trim();
            if (!text.isEmpty() && !text.equalsIgnoreCase("suggéré") && !text.equalsIgnoreCase("contrat")) {
                tags.add(text);
            }
        }

        StringBuilder raw = new StringBuilder(title);
        if (company != null)
            raw.append('\n').append(company);
        if (location != null)
            raw.append('\n').append(location);
        if (!tags.isEmpty())
            raw.append("\nTags: ").append(String.join(", ", tags));
        String rawText = raw.toString();

        ContractType contract = ContractDetector.detect(title, String.join(" ", tags));
        return new ParsedOffer(source(), title, company, location, contract, offerUrl(card.attr("href")), rawText);
    }

    /**
     * True if the badge sits above the title (it shares an ancestor with the h2 and
     * comes first).
     */
    private static boolean isBeforeTitle(Element tag, Element h2) {
        Element tagBlock = tag.closest("div");
        return tagBlock != null && tagBlock.nextElementSibling() == h2;
    }

    private static String clean(String s) {
        return s.replace(' ', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
