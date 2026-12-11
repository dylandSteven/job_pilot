package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.ingest.RawEmail;
import com.dyland.jobpilot.offer.ContractType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

public class AlertParserTest {

    public static RawEmail fixture(String file, String from) throws IOException {
        try (InputStream in = AlertParserTest.class.getResourceAsStream("/emails/" + file)) {
            String html = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return new RawEmail(file, from, "alert", html, Instant.now());
        }
    }

    @Test
    void indeed() throws IOException {
        IndeedAlertParser parser = new IndeedAlertParser();
        RawEmail email = fixture("indeed-alert.html", "Indeed <alert@indeed.com>");
        assertThat(parser.supports(email)).isTrue();

        List<ParsedOffer> offers = parser.parse(email);

        assertThat(offers).extracting(ParsedOffer::title, ParsedOffer::company, ParsedOffer::location, ParsedOffer::contract)
                .containsExactly(
                        tuple("Développeur Java / Spring Boot (H/F)", "Airbus", "Toulouse (31)", ContractType.CDI),
                        tuple("Stage - Développeur Backend Java", "CS Group", "Blagnac (31)", ContractType.STAGE),
                        tuple("Junior MERN Developer - freelance", "Some Agency", "Remote Spain only", ContractType.FREELANCE));
        assertThat(offers.get(0).url()).isEqualTo("https://fr.indeed.com/rc/clk?jk=a1b2c3d4e5f60718&tk=xyz");
        assertThat(offers).allMatch(o -> o.source() == OfferSource.INDEED);
    }

    @Test
    void hellowork() throws IOException {
        HelloworkAlertParser parser = new HelloworkAlertParser();
        RawEmail email = fixture("hellowork-alert.html", "HelloWork <alertes@hellowork.com>");
        assertThat(parser.supports(email)).isTrue();

        List<ParsedOffer> offers = parser.parse(email);

        assertThat(offers).extracting(ParsedOffer::title, ParsedOffer::company, ParsedOffer::location, ParsedOffer::contract)
                .containsExactly(
                        tuple("Alternance Développeur Full Stack Java Angular F/H", "Sopra Steria", "Toulouse - 31", ContractType.ALTERNANCE),
                        tuple("Alternance Développeur Web", "ISCOD", "Toulouse (31)", ContractType.ALTERNANCE),
                        tuple("Ingénieur DevOps Cloud H/F", "Capgemini", "Paris (75)", ContractType.CDI));
        assertThat(offers.get(0).url()).isEqualTo("https://www.hellowork.com/fr-fr/emplois/58412345.html");
    }

    @Test
    void jooble() throws IOException {
        JoobleAlertParser parser = new JoobleAlertParser();
        RawEmail email = fixture("jooble-alert.html", "Jooble <subscribe@jooble.org>");
        assertThat(parser.supports(email)).isTrue();

        List<ParsedOffer> offers = parser.parse(email);

        assertThat(offers).extracting(ParsedOffer::title, ParsedOffer::company, ParsedOffer::location, ParsedOffer::contract)
                .containsExactly(
                        tuple("Développeur Back-End Java H/F", "Thales", "Labège, Occitanie", ContractType.CDI),
                        tuple("Data Engineer Stage 6 mois", "Continental", "Toulouse", ContractType.STAGE));
    }

    @Test
    void parsersOnlyClaimTheirOwnSender() throws IOException {
        RawEmail fromIndeed = fixture("indeed-alert.html", "alert@indeed.com");
        assertThat(new HelloworkAlertParser().supports(fromIndeed)).isFalse();
        assertThat(new JoobleAlertParser().supports(fromIndeed)).isFalse();
    }
}
