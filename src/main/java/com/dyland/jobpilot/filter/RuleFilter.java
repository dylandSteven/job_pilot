package com.dyland.jobpilot.filter;

import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.offer.ContractType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Stage 2: cheap, deterministic filter. Rejects only on positive evidence;
 * an offer with unknown contract or location passes and is left to the scorer.
 *
 * <p>Created with {@link #fromFile}, it re-reads rules.yaml whenever the file changes:
 * edit the rules, then ingest or POST /api/offers/refilter, no restart needed.
 */
public class RuleFilter {

    private static final Logger log = LoggerFactory.getLogger(RuleFilter.class);

    private static final Pattern FRENCH_DEPARTMENT_OR_POSTCODE = Pattern.compile("\\((0[1-9]|[1-8]\\d|9[0-5]|2a|2b)\\)|\\b(0[1-9]|[1-8]\\d|9[0-5])\\d{3}\\b"
            // Hellowork writes "Boulogne-Billancourt - 92" (20/12/2026: 17 Paris-area offers were not seen as France)
            + "|\\s-\\s(0[1-9]|[1-8]\\d|9[0-5]|2a|2b)\\s*$");

    /** Words showing the job can be done remotely ("Peru (Remote)", "Lima (remoto)"). Hybrid is not remote. */
    private static final List<String> REMOTE_MARKERS = List.of("remote", "remoto", "teletrabajo", "100% remoto", "full remote");

    private final Path file;              // null when built from fixed rules (tests)
    private volatile FilterRules rules;
    private volatile long loadedAt;       // last-modified time of the file we loaded

    /** Fixed rules, never reloaded. Used by tests. */
    public RuleFilter(FilterRules rules) {
        this.file = null;
        this.rules = rules;
    }

    private RuleFilter(Path file) {
        this.file = file;
        reloadIfChanged();
    }

    /** Rules read from a YAML file and re-read when the file changes. */
    public static RuleFilter fromFile(Path file) {
        return new RuleFilter(file);
    }

    /** Current rules: reloads rules.yaml first if it was edited since the last load. */
    public FilterRules rules() {
        reloadIfChanged();
        return rules;
    }

    private synchronized void reloadIfChanged() {
        if (file == null) {
            return;
        }
        try {
            long modified = Files.getLastModifiedTime(file).toMillis();
            if (rules == null || modified != loadedAt) {
                rules = FilterRulesLoader.load(file);
                loadedAt = modified;
                log.info("Filter rules loaded from {}", file.toAbsolutePath());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read rules file " + file.toAbsolutePath(), e);
        }
    }

    public FilterResult evaluate(ParsedOffer offer) {
        FilterRules rules = rules();
        List<String> rejections = new ArrayList<>();

        String title = TextNormalizer.normalize(offer.title());
        String company = TextNormalizer.normalize(offer.company());
        String allText = TextNormalizer.normalize(String.join(" ",
                nz(offer.title()), nz(offer.company()), nz(offer.location()), nz(offer.rawText())));

        for (String blocked : rules.blockedCompanies()) {
            if (TextNormalizer.containsTerm(company, blocked) || TextNormalizer.containsTerm(allText, blocked)) {
                rejections.add("blocked company: " + blocked);
            }
        }

        for (String kw : rules.excludeKeywords()) {
            if (TextNormalizer.containsTerm(allText, kw)) {
                rejections.add("excluded keyword: " + kw);
            }
        }

        if (!rules.includeKeywords().isEmpty()) {
            boolean anyInclude = rules.includeKeywords().stream()
                    .anyMatch(kw -> TextNormalizer.containsTerm(title, kw) || TextNormalizer.containsTerm(allText, kw));
            if (!anyInclude) {
                rejections.add("no include keyword matched");
            }
        }

        ContractType contract = offer.contract();
        if (contract != null && contract != ContractType.UNKNOWN
                && !rules.allowedContracts().isEmpty()
                && !rules.allowedContracts().contains(contract)) {
            rejections.add("contract not allowed: " + contract);
        }

        String location = TextNormalizer.normalize(offer.location());
        if (!location.isEmpty() && !rules.allowedLocations().isEmpty()) {
            boolean anyContractOk = rules.allowedLocations().stream()
                    .anyMatch(loc -> TextNormalizer.containsTerm(location, loc));
            if (!anyContractOk) {
                // Outside the "any contract" area: some contracts (internships) are accepted anywhere in France.
                // 29/12/2026: LinkedIn writes French towns without a department ("Massy", "Palaiseau", "Buc"), so
                // internships there were rejected. For contracts accepted anywhere in France, a town with no sign of
                // another country now counts as France; the scorer still judges the offer.
                boolean inFrance = isInFrance(location, rules)
                        || (contract != null && rules.anywhereInFranceContracts().contains(contract) && !looksForeign(location));
                boolean contractOkAnywhere = contract != null && rules.anywhereInFranceContracts().contains(contract);
                if (!(inFrance && contractOkAnywhere)) {
                    rejections.add(inFrance
                            ? "location not allowed for " + (contract == null ? ContractType.UNKNOWN : contract)
                              + ": " + offer.location() + " (outside the main area, only "
                              + rules.anywhereInFranceContracts() + ")"
                            : "location not allowed: " + offer.location());
                }
            }
        }

        // Some places are accepted only when the job is remote: you can't do an on-site job in Lima from Toulouse.
        if (!location.isEmpty()) {
            boolean remoteOnlyPlace = rules.remoteOnlyLocations().stream()
                    .anyMatch(loc -> TextNormalizer.containsTerm(location, loc));
            // "Java Backend Developer - Remote Work | Colombia": the title can say it too (29/12/2026)
            boolean remote = REMOTE_MARKERS.stream().anyMatch(m -> TextNormalizer.containsTerm(location, m)
                    || TextNormalizer.containsTerm(title, m));
            if (remoteOnlyPlace && !remote) {
                rejections.add("location only accepted if remote: " + offer.location());
            }
        }

        if (rejections.isEmpty()) {
            return new FilterResult(true, List.of("passed rule filter"));
        }
        return new FilterResult(false, rejections);
    }

    /** Countries and big foreign cities seen in alerts, compared on normalized text (no accents, lower case). */
    private static final List<String> FOREIGN = List.of(
            "united states", "usa", "canada", "mexico", "colombia", "argentina", "chile", "peru", "brazil", "brasil",
            "guatemala", "ecuador", "uruguay", "costa rica", "latin america", "latam", "lima", "bogota", "spain",
            "espana", "portugal", "germany", "deutschland", "belgium", "belgique", "switzerland", "suisse",
            "united kingdom", "uk", "england", "london", "ireland", "netherlands", "italy", "poland", "india",
            "morocco", "maroc", "tunisia", "tunisie", "luxembourg", "toronto", "montreal", "new york", "madrid",
            "barcelona", "berlin", "munich", "amsterdam", "dublin", "remote");
    /** US / Canadian state codes at the end: "Irving, TX", "Toronto, ON (Hybrid)". */
    private static final java.util.regex.Pattern STATE_CODE = java.util.regex.Pattern.compile(",\\s*[a-z]{2}(\\s*\\(.*\\))?$");

    static boolean looksForeign(String normalizedLocation) {
        return STATE_CODE.matcher(normalizedLocation).find()
                || FOREIGN.stream().anyMatch(w -> TextNormalizer.containsTerm(normalizedLocation, w));
    }

    /** A French department "(13)", a French postcode "13002", or a word from france-locations. */
    private static boolean isInFrance(String normalizedLocation, FilterRules rules) {
        return FRENCH_DEPARTMENT_OR_POSTCODE.matcher(normalizedLocation).find()
                || rules.franceLocations().stream().anyMatch(w -> TextNormalizer.containsTerm(normalizedLocation, w));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
