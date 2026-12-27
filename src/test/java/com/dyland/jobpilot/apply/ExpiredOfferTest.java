package com.dyland.jobpilot.apply;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExpiredOfferTest {

    @Test
    void recognisesTakenDownOffers() {
        assertThat(ExpiredOffer.matches("Désolé, cette offre n’est plus disponible.")).isTrue();
        assertThat(ExpiredOffer.matches("CETTE OFFRE A EXPIRÉ")).isTrue();
        assertThat(ExpiredOffer.matches("No longer accepting applications")).isTrue();
        assertThat(ExpiredOffer.matches("We're sorry... the job you are trying to apply for is no longer available.")).isTrue();
    }

    @Test
    void ignoresNormalJobPages() {
        assertThat(ExpiredOffer.matches("Stage Développeur Java H/F - Postuler sur le site du recruteur")).isFalse();
        assertThat(ExpiredOffer.matches(null)).isFalse();
    }
}
