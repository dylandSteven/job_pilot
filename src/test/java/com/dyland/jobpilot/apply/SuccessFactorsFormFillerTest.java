package com.dyland.jobpilot.apply;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SuccessFactorsFormFillerTest {

    @Test
    void sourceAnswerMatchesTheAtosOptions() {
        assertThat(SuccessFactorsFormFiller.sourceOption("linkedin")).isEqualTo("LinkedIN");
        assertThat(SuccessFactorsFormFiller.sourceOption("hellowork")).isEqualTo("Job Board");
        assertThat(SuccessFactorsFormFiller.sourceOption("indeed")).isEqualTo("Job Board");
        assertThat(SuccessFactorsFormFiller.sourceOption("atos")).isEqualTo("Réponse annonce Job.atos.net");
        assertThat(SuccessFactorsFormFiller.sourceOption("")).isEqualTo("Réponse annonce Job.atos.net");
    }

    @Test
    void jobBoardNameGoesInThePreciserBox() {
        assertThat(SuccessFactorsFormFiller.sourceDetail("hellowork")).isEqualTo("Hellowork");
        assertThat(SuccessFactorsFormFiller.sourceDetail("linkedin")).isNull();
    }

    @Test
    void recognisesSuccessFactorsSites() {
        assertThat(SuccessFactorsFormFiller.isSuccessFactors("https://career5.successfactors.eu/careers?company=capgemitecP3")).isTrue();
        assertThat(SuccessFactorsFormFiller.isSuccessFactors("https://jobs.atos.net/job/x/1448449433/")).isTrue();
        assertThat(SuccessFactorsFormFiller.isSuccessFactors("https://www.hellowork.com/fr-fr/emplois/1.html")).isFalse();
    }
}
