package com.dyland.jobpilot.ingest;

import com.dyland.jobpilot.offer.ContractDetector;
import com.dyland.jobpilot.offer.ContractType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UrlCleanerAndDedupTest {

    @Test
    void stripsTrackingParams() {
        assertThat(UrlCleaner.clean("https://fr.indeed.com/rc/clk?jk=abc123&amp;from=ja&amp;utm_campaign=x"))
                .isEqualTo("https://fr.indeed.com/rc/clk?jk=abc123");
    }

    @Test
    void unwrapsRedirects() {
        assertThat(UrlCleaner.clean("https://click.example.com/r?url=https%3A%2F%2Fwww.hellowork.com%2Ffr-fr%2Femplois%2F1.html%3Futm_source%3Dmail"))
                .isEqualTo("https://www.hellowork.com/fr-fr/emplois/1.html");
    }

    @Test
    void dedupIgnoresCaseAccentsAndUrl() {
        ParsedOffer a = new ParsedOffer(OfferSource.INDEED, "Développeur Java", "Airbus", "Toulouse", null, "https://a", "");
        ParsedOffer b = new ParsedOffer(OfferSource.JOOBLE, "developpeur JAVA ", "airbus", "toulouse", null, "https://b", "");
        assertThat(DedupKeys.of(a)).isEqualTo(DedupKeys.of(b));
    }

    @Test
    void detectsContracts() {
        assertThat(ContractDetector.detect("Alternance Développeur")).isEqualTo(ContractType.ALTERNANCE);
        assertThat(ContractDetector.detect("Stage 6 mois")).isEqualTo(ContractType.STAGE);
        assertThat(ContractDetector.detect("CDI · Télétravail")).isEqualTo(ContractType.CDI);
        assertThat(ContractDetector.detect("Backend developer")).isEqualTo(ContractType.UNKNOWN);
    }
}
