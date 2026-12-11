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
 * <p>Subclasses only declare how to recognise the sender and the job links. Job boards change
 * their email templates, so when a parser stops finding offers, dump a real email
 * (jobpilot.gmail.dump-dir), add it under src/test/resources/emails and adjust the pattern.
 */
public abstract class LinkCardAlertParser implements AlertParser {

    private static final Set<String> BLOCK_TAGS = Set.of(
            "p", "div", "td", "th", "tr", "li", "br", "h1", "h2", "h3", "h4", "h5", "h6", "table", "tbody", "section");

    private static final Pattern NOISE = Pattern.compile(
            "^(voir l'offre|voir l offre|postuler|candidater|view job|apply( now)?|see job|en savoir plus|"
                    + "nouveau|new|sponsorise|sponsored|easily apply|candidature simplifiee|repondre rapidement|"
                    + "il y a .*|publie .*|posted .*|\\d+ (jours?|days?|heures?|hours?) ago|"
                    + "se desabonner|unsubscribe|.*\\d+ ?(€|k€|eur).*)$");

    private static final Pattern LOCATION_HINT = Pattern.compile(
            "\\(\\d{2,3}\\)|\\b\\d{5}\\b|teletravail|remote|hybride|hybrid|france|toulouse|paris|lyon|bordeaux|marseille|nantes|lille|montpellier|occitanie|,\\s*[a-z-]+$");

    private static final int MAX_CARD_DEPTH = 8;

    protected abstract Pattern jobLinkPattern();

    protected abstract List<String> senderMarkers();

    /**
     * Pattern whose group 1 identifies the job inside a link (Indeed's jk, Hellowork's offer number...).
     * Title link, logo and "Postuler" button of one card share it even when tracking params differ.
     */
    protected abstract Pattern jobIdPattern();

    String jobKey(String href) {
        String cleaned = UrlCleaner.clean(href);
        Matcher m = jobIdPattern().matcher(cleaned);
        return m.find() ? m.group(1) : cleaned;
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
                .filter(a -> jobLinkPattern().matcher(a.attr("href")).find())
                .toList();

        // Several links (logo, title, "apply" button) often point to the same job: keep the first card per title+company.
        Map<String, ParsedOffer> offers = new LinkedHashMap<>();
        for (Element link : jobLinks) {
            ParsedOffer offer = toOffer(link, jobLinks);
            if (offer != null) {
                String key = TextNormalizer.normalize(offer.title()) + "|" + TextNormalizer.normalize(offer.company());
                offers.putIfAbsent(key, offer);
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

        String location = rest.stream().filter(LinkCardAlertParser::looksLikeLocation).findFirst().orElse(null);
        String company = rest.stream()
                .filter(l -> !l.equals(location))
                .filter(l -> ContractDetector.detect(l) == ContractType.UNKNOWN)
                .findFirst().orElse(null);

        String rawText = String.join("\n", cardLines);
        ContractType contract = ContractDetector.detect(rawText);
        String url = UrlCleaner.clean(link.attr("href"));
        return new ParsedOffer(source(), title, company, location, contract, url, rawText);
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
            String line = raw.replace(' ', ' ').replaceAll("\\s+", " ").trim();
            if (!line.isEmpty() && (lines.isEmpty() || !lines.get(lines.size() - 1).equals(line))) {
                lines.add(line);
            }
        }
        return lines;
    }

    static boolean isNoise(String line) {
        return NOISE.matcher(TextNormalizer.normalize(line)).matches();
    }

    static boolean looksLikeLocation(String line) {
        return LOCATION_HINT.matcher(TextNormalizer.normalize(line)).find();
    }
}
