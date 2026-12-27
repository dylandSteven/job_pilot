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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Welcome to the Jungle "Les nouveautés du jour pour Scaleway, SOGECLAIR" emails (alerts@welcometothejungle.com,
 * 27/12/2026): new jobs at the companies you follow. Each job is three lines: company, title, "CDI - Paris".
 * The company header ("Scaleway / Voir le profil / 2 nouveaux jobs") is not a job.
 *
 * <p>Links are SendGrid tracking links whose target is encrypted (it can't be read from the email), and they are
 * personal. So the stored URL is a Welcome to the Jungle search for the title at that company, which leads to the
 * same offer without any personal tracking.
 */
@Component
public class WelcomeToTheJungleAlertParser implements AlertParser {

    /** "CDI - Paris", "CDD / Temporaire - Paris", "Stage - Paris", "Autres - Occitanie", "CDI - Boulogne-Billancourt". */
    private static final Pattern CONTRACT_PLACE = Pattern.compile(
            "^(CDI|CDD[^-]*|Stage|Alternance|Freelance|VIE|Intérim|Interim|Temps partiel|Autres|Other|Full-Time|Internship"
                    + "|Apprenticeship)\\s+-\\s+(.+)$", Pattern.CASE_INSENSITIVE);

    @Override
    public OfferSource source() {
        return OfferSource.WELCOME_TO_THE_JUNGLE;
    }

    @Override
    public boolean supports(RawEmail email) {
        String from = email.from() == null ? "" : email.from().toLowerCase(Locale.ROOT);
        return from.contains("welcometothejungle");
    }

    @Override
    public List<ParsedOffer> parse(RawEmail email) {
        if (email.html() == null || email.html().isBlank()) {
            return List.of();
        }
        Document doc = Jsoup.parse(email.html());
        Element body = doc.body() == null ? doc : doc.body();
        List<String> lines = LinkCardAlertParser.textLines(body);
        List<ParsedOffer> offers = new ArrayList<>();
        for (int i = 2; i < lines.size(); i++) {
            Matcher m = CONTRACT_PLACE.matcher(lines.get(i));
            if (!m.matches()) {
                continue;
            }
            String title = lines.get(i - 1);
            String company = lines.get(i - 2);
            if (title.equalsIgnoreCase(company) || LinkCardAlertParser.isNoise(title)) {
                continue;
            }
            String location = m.group(2).trim();
            ContractType contract = ContractDetector.detect(m.group(1));
            if (contract == ContractType.UNKNOWN) {
                contract = ContractDetector.detect(title);
            }
            String url = "https://www.welcometothejungle.com/fr/jobs?query="
                    + URLEncoder.encode(title + " " + company, StandardCharsets.UTF_8);
            offers.add(new ParsedOffer(source(), title, company, location, contract, url,
                    company + "\n" + title + "\n" + lines.get(i)));
        }
        return offers;
    }
}
