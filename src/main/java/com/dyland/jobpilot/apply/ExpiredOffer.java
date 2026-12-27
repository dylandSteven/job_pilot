package com.dyland.jobpilot.apply;

import com.microsoft.playwright.Page;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/** Recognises a job page that says the offer is gone (20/12/2026: some batch offers had expired). */
final class ExpiredOffer {

    /** Compared without accents and in lower case. */
    static final List<String> PHRASES = List.of(
            "cette offre n'est plus disponible", "l'offre n'est plus disponible", "offre n'est plus disponible",
            "cette offre a expire", "offre expiree", "cette offre n'est plus en ligne", "n'est plus en ligne",
            "ce poste n'est plus disponible", "cette annonce n'est plus disponible", "annonce expiree",
            "this job is no longer available", "no longer accepting applications", "this job has expired",
            "job is no longer available", "position has been filled",
            // Thales, 27/12/2026: "the job you are trying to apply for is no longer available"
            "is no longer available", "n'est plus disponible");

    private ExpiredOffer() {
    }

    static boolean says(Page page) {
        try {
            String text = page.locator("body").innerText();
            return matches(text);
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean matches(String text) {
        if (text == null) {
            return false;
        }
        String t = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replace('’', '\'');
        return PHRASES.stream().anyMatch(t::contains);
    }
}
