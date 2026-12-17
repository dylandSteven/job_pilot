package com.dyland.jobpilot.apply;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HelloworkFormFillerTest {

    @Test
    void messageDropsTheSubjectLine() {
        String body = "Objet : Candidature – Stage Java\n\nMadame, Monsieur,\n\nTexte.";
        assertThat(HelloworkFormFiller.asMessage(body)).isEqualTo("Madame, Monsieur,\n\nTexte.");
    }

    @Test
    void messageWithoutSubjectIsUnchanged() {
        assertThat(HelloworkFormFiller.asMessage("Madame, Monsieur,\n\nTexte.")).isEqualTo("Madame, Monsieur,\n\nTexte.");
    }
}
