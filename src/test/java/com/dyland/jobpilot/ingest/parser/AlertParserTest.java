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

    /** Real Jooble card digest (scrubbed): 10 cards, ids job-card-link / company-name, login token in links. */
    @Test
    void joobleRealCardDigest() throws IOException {
        JoobleAlertParser parser = new JoobleAlertParser();
        RawEmail email = fixture("jooble-digest-real.html", "Jooble <subscribe@fr.jooble.org>");

        List<ParsedOffer> offers = parser.parse(email);

        assertThat(offers).hasSize(10);
        ParsedOffer capgemini = offers.get(0);
        assertThat(capgemini.title()).isEqualTo("Développeuse / développeur Java Angular - Stage H/F (Stage)");
        assertThat(capgemini.company()).isEqualTo("CAPGEMINI FRANCE");
        assertThat(capgemini.location()).isEqualTo("Toulouse");
        assertThat(capgemini.contract()).isEqualTo(ContractType.STAGE);
        assertThat(capgemini.url()).isEqualTo("https://fr.jooble.org/away/120025991344942236");

        // The "Candidature en 1 clic" badge must never end up as company or title.
        assertThat(offers).noneMatch(o -> o.company() == null || o.company().contains("clic"));
        assertThat(offers).noneMatch(o -> o.title().contains("clic"));
        // Login tokens must not be stored.
        assertThat(offers).noneMatch(o -> o.url().contains("token"));

        ParsedOffer devoteam = offers.stream().filter(o -> o.company().equals("Devoteam")).findFirst().orElseThrow();
        assertThat(devoteam.title()).isEqualTo("Cloud Developer H/F");
        assertThat(devoteam.url()).isEqualTo("https://fr.jooble.org/redir/jdp?uid=-7530388519666848726");
        assertThat(offers.get(1).rawText()).contains("Tags: Septembre");
    }

    /** Real Hellowork alert (scrubbed): links are Base64 tracking links that contain the recipient's email. */
    @Test
    void welcomeToTheJungleCompanyAlert() throws IOException {
        // Real "Les nouveautés du jour pour Scaleway, SOGECLAIR" email (27/12/2026, tracking links removed): 8 jobs
        WelcomeToTheJungleAlertParser parser = new WelcomeToTheJungleAlertParser();
        RawEmail email = fixture("wttj-alert.html", "Welcome to the Jungle <alerts@welcometothejungle.com>");
        assertThat(parser.supports(email)).isTrue();

        List<ParsedOffer> offers = parser.parse(email);

        assertThat(offers).hasSize(8);
        ParsedOffer first = offers.get(0);
        assertThat(first.title()).isEqualTo("Storage - Software Engineer - Block");
        assertThat(first.company()).isEqualTo("Scaleway");
        assertThat(first.location()).isEqualTo("Paris");
        assertThat(first.contract()).isEqualTo(ContractType.CDI);
        assertThat(first.url()).startsWith("https://www.welcometothejungle.com/fr/jobs?query=");
        // company headers ("Scaleway / Voir le profil") are not jobs
        assertThat(offers).noneMatch(o -> o.title().equals("Voir le profil") || o.title().equals(o.company()));
        assertThat(offers.get(1).contract()).isEqualTo(ContractType.CDD);   // "CDD / Temporaire - Paris"
    }

    @Test
    void computrabajoListAlert() throws IOException {
        // Real "Tu lista de empleos" email (20/12/2026, scrubbed): 7 cards, tracking links ?url=<offer url>
        ComputrabajoAlertParser parser = new ComputrabajoAlertParser();
        RawEmail email = fixture("computrabajo-alert.html", "Tu lista de empleos de Computrabajo <trabajos_pe@computrabajo.com>");
        assertThat(parser.supports(email)).isTrue();

        List<ParsedOffer> offers = parser.parse(email);

        assertThat(offers).hasSize(7);
        ParsedOffer first = offers.get(0);
        assertThat(first.title()).isEqualTo("Analista de Desarrollo de Soluciones");
        assertThat(first.company()).isEqualTo("Khana Consultores S.A.C.");
        assertThat(first.location()).isEqualTo("San Isidro, Lima");
        assertThat(first.url()).isEqualTo("https://pe.computrabajo.com/ofertas-de-trabajo/"
                + "oferta-de-trabajo-de-analista-de-desarrollo-de-soluciones-en-san-isidro-63538829257B416561373E686DCF3405");
        // rating "4.1" is not the company; a company with "PERU" in its name is not the location
        assertThat(offers).anyMatch(o -> "Textiles Camones".equals(o.company()));
        assertThat(offers).anyMatch(o -> "Lurin, Lima".equals(o.location())
                && "ASESORIA DE SERVICIOS PERU TOTAL CONFIANZA".equals(o.company()));
        assertThat(offers).noneMatch(o -> o.url().contains("go.computrabajo.com") || o.url().contains("utm_"));
    }

    @Test
    void helloworkRealAlert() throws IOException {
        HelloworkAlertParser parser = new HelloworkAlertParser();
        RawEmail email = fixture("hellowork-real.html", "Hellowork notifications <notification@emails.hellowork.com>");
        assertThat(parser.supports(email)).isTrue();

        List<ParsedOffer> offers = parser.parse(email);

        assertThat(offers).hasSize(13);   // 4 matches + 9 "on a pensé à vous"
        ParsedOffer first = offers.get(0);
        assertThat(first.title()).contains("Computer Vision 2D - 3D");
        assertThat(first.company()).isEqualTo("Biotech Dental");
        assertThat(first.location()).isEqualTo("Labège - 31");
        assertThat(first.contract()).isEqualTo(ContractType.CDI);
        assertThat(first.url()).isEqualTo("https://www.hellowork.com/fr-fr/emplois/86078402.html");
        // The tracking links carry the email address: stored URLs must not.
        assertThat(offers).noneMatch(o -> o.url().contains("emails.hellowork.com"));
        assertThat(offers).anyMatch(o -> o.location() != null && o.location().startsWith("Paris 15e"));
    }

    @Test
    void parsersOnlyClaimTheirOwnSender() throws IOException {
        RawEmail fromIndeed = fixture("indeed-alert.html", "alert@indeed.com");
        assertThat(new HelloworkAlertParser().supports(fromIndeed)).isFalse();
        assertThat(new JoobleAlertParser().supports(fromIndeed)).isFalse();
    }
}
