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
        FilterResult r = filter.evaluate(offer("Junior MERN developer", "Agency", "Remote Spain only", ContractType.FREELANCE));
        assertThat(r.passed()).isFalse();
        assertThat(r.reasons()).anyMatch(s -> s.contains("junior mern"));
        assertThat(r.reasons()).anyMatch(s -> s.contains("contract not allowed"));
    }

    @Test
    void rejectsOtherCities() {
        FilterResult r = filter.evaluate(offer("Ingénieur DevOps", "Capgemini", "Paris (75)", ContractType.CDI));
        assertThat(r.passed()).isFalse();
        assertThat(r.reasons()).anyMatch(s -> s.startsWith("location not allowed"));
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
