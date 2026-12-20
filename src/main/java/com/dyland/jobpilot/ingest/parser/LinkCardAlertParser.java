package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.filter.TextNormalizer;
import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.ingest.RawEmail;
import com.dyland.jobpilot.ingest.UrlCleaner;
import com.dyland.jobpilot.offer.ContractDetector;
import com.dyland.jobpilot.offer.ContractType;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared strategy for alert emails: every job is a "card" (table cell or div) containing
 * one link to the job page, the title, then company and location lines.
 *
 * <p>Subclasses declare how to recognise the sender and the job links. By default that is done with
 * regex patterns; a board whose links need real code (Indeed hides them in compressed tracking
 * links) overrides {@link #isJobLink}, {@link #jobKey} and {@link #offerUrl}. Job boards change
 * their email templates, so when a parser stops finding offers, dump a real email
 * (jobpilot.gmail.dump-dir), add it under src/test/resources/emails and adjust the pattern.
 */
public abstract class LinkCardAlertParser implements AlertParser {

    private static final Set<String> BLOCK_TAGS = Set.of(
            "p", "div", "td", "th", "tr", "li", "br", "h1", "h2", "h3", "h4", "h5", "h6", "table", "tbody", "section");

    private static final Pattern NOISE = Pattern.compile(
            "^(voir l'offre|voir l offre|voir l'emploi|voir l emploi|voir l'annonce|voir l annonce|postuler|candidater|view job|apply( now)?|see job|en savoir plus|"
                    + "nouveau|new|sponsorise|sponsored|easily apply|candidature simplifiee|repondre rapidement|"
                    + "il y a .*|publie .*|posted .*|\\d+ (jours?|days?|heures?|hours?) ago|"
                    + "se desabonner|unsubscribe|.*\\d+ ?(€|k€|eur).*|"
                    + "ver empleo|ver oferta|mas informacion|postularme|postulate|postular ahora|"
                    // Computrabajo (20/12/2026): company rating "4.1", "Hace 2 dias (actualizada)", "Ayer", salary
                    + "\\d[.,]\\d|hace \\d+ .*|ayer.*|hoy.*|s/\\.? ?[\\d.,]+.*)$");

    /** Unambiguous location markers: a department "(31)" or "City - 31", a postcode, or a work-mode tag "(Hybrid)". */
    private static final Pattern STRONG_LOCATION = Pattern.compile(
            "\\(\\d{2,3}\\)|\\b\\d{5}\\b|\\((remote|hybrid|hybride|on-site|presentiel|teletravail)\\)"
                    + "|^[\\p{L}\\p{N}' -]+ - (\\d{2}|2a|2b|9[78]\\d)$");   // Hellowork: "Labège - 31", "Paris 15e - 75"

    /** Weak hints: a city or region name. Company names can contain them too ("Liebherr-Aerospace Toulouse SAS"). */
    private static final Pattern LOCATION_HINT = Pattern.compile(
            "teletravail|remote|hybride|hybrid|france|toulouse|paris|lyon|bordeaux|marseille|nantes|lille|montpellier|occitanie|lima|peru|,\\s*[a-z-]+$");

    private static final int MAX_CARD_DEPTH = 8;

    protected abstract Pattern jobLinkPattern();

    protected abstract List<String> senderMarkers();

    /**
     * Pattern whose group 1 identifies the job inside a link (Indeed's jk, Hellowork's offer number...).
     * Title link, logo and "Postuler" button of one card share it even when tracking params differ.
     */
    protected abstract Pattern jobIdPattern();

    // ---- Template Method hooks: defaults use the patterns, subclasses may override ----

    /** Does this link point to a job? Default: the href matches {@link #jobLinkPattern()}. */
    protected boolean isJobLink(String href) {
        return jobLinkPattern().matcher(href).find();
    }

    /**
     * Identity of the job behind a link. Title link, logo and "apply" button of one card must
     * return the same key. Default: group 1 of {@link #jobIdPattern()}, else the cleaned URL.
     */
    protected String jobKey(String href) {
        String cleaned = UrlCleaner.clean(href);
        Matcher m = jobIdPattern().matcher(cleaned);
        return m.find() ? m.group(1) : cleaned;
    }

    /** URL stored for the offer. Default: href without tracking parameters. */
    protected String offerUrl(String href) {
        return UrlCleaner.clean(href);
    }

    @Override
    public boolean supports(RawEmail email) {
        String from = email.from() == null ? "" : email.from().toLowerCase(Locale.ROOT);
        return senderMarkers().stream().anyMatch(from::contains);
    }

    @Override
    public List<ParsedOffer> parse(RawEmail email) {
        if (email.html() == null || email.html().isBlank()) {
            return List.of();
        }
        Document doc = Jsoup.parse(email.html());
        List<Element> jobLinks = doc.select("a[href]").stream()
                .filter(a -> isJobLink(a.attr("href")))
                .toList();

        // Several links (title, logo, "apply" button) point to the same job: keep one offer per job key.
        // Known button texts are skipped as noise; if an unknown one slips through ("Voir l'emploi"),
        // the real title still wins because it is longer.
        Map<String, ParsedOffer> offers = new LinkedHashMap<>();
        for (Element link : jobLinks) {
            ParsedOffer offer = toOffer(link, jobLinks);
            if (offer != null) {
                offers.merge(jobKey(link.attr("href")), offer,
                        (kept, candidate) -> candidate.title().length() > kept.title().length() ? candidate : kept);
            }
        }
        return new ArrayList<>(offers.values());
    }

    private ParsedOffer toOffer(Element link, List<Element> allJobLinks) {
        List<String> linkLines = textLines(link);
        String title = linkLines.stream().filter(l -> !isNoise(l)).findFirst().orElse(null);
        if (title == null) {
            return null;
        }

        Element card = findCard(link, allJobLinks);
        List<String> cardLines = textLines(card);
        int titleIdx = cardLines.indexOf(title);
        List<String> rest = new ArrayList<>();
        for (int i = titleIdx + 1; i < cardLines.size(); i++) {
            String line = cardLines.get(i);
            if (!isNoise(line) && !line.equals(title)) {
                rest.add(line);
            }
        }

        // Prefer a line with a postcode or "(31)" over a line that merely contains a city name.
        String location = pickLocation(rest).orElse(null);
        String company = rest.stream()
                .filter(l -> !l.equals(location))
                .filter(l -> ContractDetector.detect(l) == ContractType.UNKNOWN)
                .findFirst().map(this::cleanCompany).orElse(null);

        String rawText = String.join("\n", cardLines);
        ContractType contract = ContractDetector.detect(rawText);
        String url = offerUrl(link.attr("href"));
        return new ParsedOffer(source(), title, company, location, contract, url, rawText);
    }

    /** Hook to tidy the company line (Computrabajo puts the rating in front: "4.1 Textiles Camones"). */
    protected String cleanCompany(String company) {
        return company;
    }

    /** Location among the card lines after the title. Default: a postcode / "(31)" line, else a city-name line. */
    protected java.util.Optional<String> pickLocation(List<String> rest) {
        return rest.stream().filter(LinkCardAlertParser::isStrongLocation).findFirst()
                .or(() -> rest.stream().filter(LinkCardAlertParser::looksLikeLocation).findFirst());
    }

    /** Climb from the link to the largest ancestor that still contains only this job. */
    private Element findCard(Element link, List<Element> allJobLinks) {
        String ownKey = jobKey(link.attr("href"));
        Element card = link;
        Element current = link.parent();
        int depth = 0;
        while (current != null && depth < MAX_CARD_DEPTH && !"body".equals(current.tagName())) {
            final Element scope = current;
            // Another job = different job id AND a real title (logos and "Postuler" buttons don't count).
            boolean containsOtherJob = allJobLinks.stream()
                    .filter(other -> other != link && isDescendant(other, scope))
                    .anyMatch(other -> !jobKey(other.attr("href")).equals(ownKey)
                            && !other.text().isBlank() && !isNoise(other.text()));
            if (containsOtherJob) {
                break;
            }
            card = current;
            current = current.parent();
            depth++;
        }
        return card;
    }

    private static boolean isDescendant(Element el, Element ancestor) {
        for (Element p = el; p != null; p = p.parent()) {
            if (p == ancestor) {
                return true;
            }
        }
        return false;
    }

    /** Visible text split on block boundaries, trimmed, blanks and consecutive duplicates removed. */
    static List<String> textLines(Element root) {
        StringBuilder sb = new StringBuilder();
        root.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode t) {
                    sb.append(t.text());
                } else if (node instanceof Element e && BLOCK_TAGS.contains(e.tagName())) {
                    sb.append('\n');
                }
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element e && BLOCK_TAGS.contains(e.tagName())) {
                    sb.append('\n');
                }
            }
        });
        List<String> lines = new ArrayList<>();
        for (String raw : sb.toString().split("\n")) {
            String line = raw.replaceAll("[\u200B\u200C\u200D\uFEFF]", "").replace(' ', ' ').replaceAll("\\s+", " ").trim();
            if (!line.isEmpty() && (lines.isEmpty() || !lines.get(lines.size() - 1).equals(line))) {
                lines.add(line);
            }
        }
        return lines;
    }

    static boolean isNoise(String line) {
        return NOISE.matcher(TextNormalizer.normalize(line)).matches();
    }

    static boolean isStrongLocation(String line) {
        return STRONG_LOCATION.matcher(TextNormalizer.normalize(line)).find();
    }

    static boolean looksLikeLocation(String line) {
        String normalized = TextNormalizer.normalize(line);
        return STRONG_LOCATION.matcher(normalized).find() || LOCATION_HINT.matcher(normalized).find();
    }
}
