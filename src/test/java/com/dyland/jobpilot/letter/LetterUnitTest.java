package com.dyland.jobpilot.letter;

import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.offer.ContractType;
import com.dyland.jobpilot.offer.Offer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LetterUnitTest {

    private static Offer offer(String title, String location) {
        return new Offer(OfferSource.LINKEDIN_ALERT, "https://example.com/1", title, "Company", location,
                ContractType.UNKNOWN, "", java.time.Instant.now(), "key-" + title, null, true, "");
    }

    @Test
    void picksLanguageFromTitleThenCountry() {
        assertThat(LanguagePicker.pick(offer("Développeur Java H/F", "Toulouse (31)"))).isEqualTo(LetterLanguage.FR);
        assertThat(LanguagePicker.pick(offer("Cloud Developer H/F", "Toulouse"))).isEqualTo(LetterLanguage.FR);
        assertThat(LanguagePicker.pick(offer("Desarrollador Backend (Java)", "Lima (Hybrid)"))).isEqualTo(LetterLanguage.ES);
        assertThat(LanguagePicker.pick(offer("Java Developer", "Lima (Hybrid)"))).isEqualTo(LetterLanguage.ES);
        assertThat(LanguagePicker.pick(offer("Backend Engineer", "Berlin"))).isEqualTo(LetterLanguage.EN);
    }

    @Test
    void languageIsStoredAsLowercaseCode() {
        LetterLanguage.DbConverter converter = new LetterLanguage.DbConverter();
        assertThat(converter.convertToDatabaseColumn(LetterLanguage.FR)).isEqualTo("fr");
        assertThat(converter.convertToEntityAttribute("es")).isEqualTo(LetterLanguage.ES);
    }

    @Test
    void statusFlowNeedsApprovalBeforeSent() {
        Letter letter = new Letter(offer("Dev", "Toulouse"), LetterLanguage.FR, "Madame, Monsieur...", "test", 1L);
        assertThat(letter.getStatus()).isEqualTo(LetterStatus.DRAFT);
        assertThatThrownBy(letter::markSent).isInstanceOf(IllegalStateException.class);

        letter.approve();
        letter.markSent();
        assertThat(letter.getStatus()).isEqualTo(LetterStatus.SENT);
        assertThatThrownBy(() -> letter.edit("new text")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cleansModelChatter() {
        assertThat(LetterService.cleanAnswer("Voici la lettre :\nMadame, Monsieur,")).isEqualTo("Madame, Monsieur,");
        assertThat(LetterService.cleanAnswer("```\nDear Hiring Team,\n```")).isEqualTo("Dear Hiring Team,");
    }

    @Test
    void lintFindsOverstatementsAndCompanyPraise() {
        String atos = "Votre engagement dans des environnements complexes résonne avec mon parcours. "
                + "Ces expériences m'ont permis de maîtriser le cycle de vie. Chez Radar 365, j'ai géré des projets.";
        assertThat(LetterLint.check(atos)).contains("votre engagement", "maitriser", "j'ai gere");

        String clean = "J'ai développé des microservices de paiement en Java et contribué à la géolocalisation.";
        assertThat(LetterLint.check(clean)).isEmpty();
        assertThat(LetterLint.check("Estoy abierto a reubicarme")).contains("reubicarme");
    }
}
