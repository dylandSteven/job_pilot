package com.dyland.jobpilot.offer;

import com.dyland.jobpilot.ingest.OfferSource;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ApplicationStatusTest {

    private static Offer offer() {
        return new Offer(OfferSource.HELLOWORK, "https://example.com/1", "Développeur Java", "Acme", "Toulouse - 31",
                ContractType.CDI, "", Instant.EPOCH, "k1", null, true, null);
    }

    @Test
    void newOfferIsNotApplied() {
        assertThat(offer().getApplicationStatus()).isEqualTo(ApplicationStatus.NEW);
        assertThat(offer().isApplied()).isFalse();
    }

    @Test
    void markAppliedKeepsFirstDate() {
        Offer o = offer();
        Instant first = Instant.parse("2026-12-14T10:00:00Z");
        o.markApplied(first, "R0344270", "via filler");
        o.markApplied(first.plusSeconds(3600), null, null);

        assertThat(o.getApplicationStatus()).isEqualTo(ApplicationStatus.APPLIED);
        assertThat(o.getAppliedAt()).isEqualTo(first);
        assertThat(o.getApplicationRef()).isEqualTo("R0344270");
        assertThat(o.getApplicationNote()).isEqualTo("via filler");
    }

    @Test
    void markAppliedDoesNotUndoLaterStatus() {
        Offer o = offer();
        o.changeStatus(ApplicationStatus.INTERVIEW, Instant.EPOCH, null);
        o.markApplied(Instant.EPOCH, null, null);
        assertThat(o.getApplicationStatus()).isEqualTo(ApplicationStatus.INTERVIEW);
    }

    @Test
    void backToNewClearsTheApplication() {
        Offer o = offer();
        o.markApplied(Instant.EPOCH, "R1", null);
        o.changeStatus(ApplicationStatus.NEW, Instant.EPOCH, "marked by mistake");
        assertThat(o.isApplied()).isFalse();
        assertThat(o.getAppliedAt()).isNull();
    }

    @Test
    void sameJobTitleIgnoresGenderTagsContractAndAccents() {
        assertThat(ApplicationService.normalizeTitle("Stage - Développeur Java (H/F)"))
                .isEqualTo(ApplicationService.normalizeTitle("Developpeur Java F/H"));
        assertThat(ApplicationService.normalizeTitle("Développeur Java"))
                .isNotEqualTo(ApplicationService.normalizeTitle("Développeur Python"));
    }
}
