package com.dyland.jobpilot.filter;

import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.offer.ContractType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs against the real config/rules.yaml, so editing the rules can break these on purpose. */
class RuleFilterTest {

    private static RuleFilter filter;

    @BeforeAll
    static void load() {
        filter = new RuleFilter(FilterRulesLoader.load(Path.of("config/rules.yaml")));
    }

    private static ParsedOffer offer(String title, String company, String location, ContractType contract) {
        return new ParsedOffer(OfferSource.INDEED, title, company, location, contract, "https://example.test", title);
    }

    @Test
    void passesJavaBackendInToulouse() {
        FilterResult r = filter.evaluate(offer("Développeur Java Spring Boot", "Airbus", "Toulouse (31)", ContractType.CDI));
        assertThat(r.passed()).as(r.reasonsAsText()).isTrue();
    }

    @Test
    void passesWhenLocationAndContractUnknown() {
        FilterResult r = filter.evaluate(offer("Backend developer", "Acme", null, ContractType.UNKNOWN));
        assertThat(r.passed()).isTrue();
    }

    @Test
    void rejectsBlockedCompany() {
        FilterResult r = filter.evaluate(offer("Alternance Développeur Web", "ISCOD", "Toulouse", ContractType.ALTERNANCE));
        assertThat(r.passed()).isFalse();
        assertThat(r.reasons()).anyMatch(s -> s.contains("iscod"));
    }

    @Test
    void rejectsExcludedKeywords() {
        // FREELANCE is an allowed contract since 20/12/2026; INTERIM is still not
        FilterResult r = filter.evaluate(offer("Junior MERN developer", "Agency", "Remote Spain only", ContractType.INTERIM));
        assertThat(r.passed()).isFalse();
        assertThat(r.reasons()).anyMatch(s -> s.contains("junior mern"));
        assertThat(r.reasons()).anyMatch(s -> s.contains("contract not allowed"));
    }

    @Test
    void passesInternshipsInFrenchTownsWithoutDepartment() {
        // LinkedIn, 29/12/2026: "STAGE - Développement Java d'un outil de simulation aérienne | Massy"
        FilterResult r = filter.evaluate(offer("STAGE - Développement Java d'un outil de simulation", "Thales", "Massy",
                ContractType.STAGE));
        assertThat(r.passed()).as(r.reasonsAsText()).isTrue();
        FilterResult us = filter.evaluate(offer("Stage Java developer", "Acme", "Irving, TX", ContractType.STAGE));
        assertThat(us.passed()).isFalse();
        FilterResult cdi = filter.evaluate(offer("Développeur Java", "Acme", "Massy", ContractType.CDI));
        assertThat(cdi.passed()).isFalse();
    }

    @Test
    void passesFreelanceInToulouse() {
        FilterResult r = filter.evaluate(offer("Développeur Java freelance", "Client", "Toulouse (31)", ContractType.FREELANCE));
        assertThat(r.passed()).as(r.reasonsAsText()).isTrue();
    }

    @Test
    void rejectsOtherCities() {
        FilterResult r = filter.evaluate(offer("Ingénieur DevOps", "Capgemini", "Paris (75)", ContractType.CDI));
        assertThat(r.passed()).isFalse();
        assertThat(r.reasons()).anyMatch(s -> s.startsWith("location not allowed"));
    }

    @Test
    void passesInternshipsAnywhereInFrance() {
        FilterResult r = filter.evaluate(offer("Stage - Développeur Java", "Atos", "13002 Marseille", ContractType.STAGE));
        assertThat(r.passed()).as(r.reasonsAsText()).isTrue();
    }

    @Test
    void passesInternshipsInHelloworkDepartmentFormat() {
        // Hellowork writes "City - 92": that is France too (20/12/2026)
        FilterResult r = filter.evaluate(offer("Stage - Développeur Java", "Capgemini", "Boulogne-Billancourt - 92",
                ContractType.STAGE));
        assertThat(r.passed()).as(r.reasonsAsText()).isTrue();
        FilterResult cdi = filter.evaluate(offer("Développeur Java", "Capgemini", "Neuilly-sur-Seine - 92",
                ContractType.CDI));
        assertThat(cdi.reasons()).anyMatch(s -> s.startsWith("location not allowed for CDI"));
    }

    @Test
    void rejectsJobsOutsideToulouseUnlessInternship() {
        FilterResult cdi = filter.evaluate(offer("Développeur Java", "Atos", "Bordeaux (33)", ContractType.CDI));
        FilterResult unknown = filter.evaluate(offer("Développeur Java", "Atos", "Lyon", ContractType.UNKNOWN));
        assertThat(cdi.passed()).isFalse();
        assertThat(unknown.passed()).isFalse();
        assertThat(cdi.reasons()).anyMatch(s -> s.startsWith("location not allowed for CDI"));
    }

    @Test
    void passesAnyContractInToulouseAndRemotePeru() {
        assertThat(filter.evaluate(offer("Développeur Java", "Airbus", "Blagnac (31)", ContractType.CDI)).passed()).isTrue();
        assertThat(filter.evaluate(offer("Java Developer", "NTT DATA", "Peru (Remote)", ContractType.UNKNOWN)).passed()).isTrue();
        assertThat(filter.evaluate(offer("Backend Developer", "Talan", "Lima Metropolitan Area (Remote)", ContractType.UNKNOWN)).passed()).isTrue();
    }

    @Test
    void rejectsPeruUnlessRemote() {
        FilterResult hybrid = filter.evaluate(offer("Desarrollador Java", "BCP", "Lima (Hybrid)", ContractType.UNKNOWN));
        FilterResult onSite = filter.evaluate(offer("Practicante de Tecnología", "Universia Perú", "Lima (On-site)", ContractType.UNKNOWN));
        FilterResult noInfo = filter.evaluate(offer("Backend Developer", "Inetum", "Lima Metropolitan Area", ContractType.UNKNOWN));
        assertThat(hybrid.passed()).isFalse();
        assertThat(onSite.passed()).isFalse();
        assertThat(noInfo.passed()).isFalse();
        assertThat(onSite.reasons()).anyMatch(s -> s.startsWith("location only accepted if remote"));
    }

    @Test
    void rejectsOffTopicJobs() {
        FilterResult r = filter.evaluate(offer("Conseiller de vente", "Decathlon", "Toulouse", ContractType.CDI));
        assertThat(r.passed()).isFalse();
        assertThat(r.reasons()).contains("no include keyword matched");
    }

    @Test
    void emptyRulesPassEverything() {
        FilterResult r = new RuleFilter(FilterRules.empty())
                .evaluate(offer("Anything", "Anyone", "Anywhere", ContractType.INTERIM));
        assertThat(r.passed()).isTrue();
    }
}
