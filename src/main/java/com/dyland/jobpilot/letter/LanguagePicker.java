package com.dyland.jobpilot.letter;

import com.dyland.jobpilot.filter.TextNormalizer;
import com.dyland.jobpilot.offer.Offer;

import java.util.List;

/**
 * Picks the letter language from the offer: write in the language the offer is written in.
 * Order: words in the title first (most reliable), then the country, then English.
 * You can always force another language when generating.
 */
public final class LanguagePicker {

    private static final List<String> FRENCH_MARKERS = List.of(
            "h/f", "f/h", "(h/f)", "developpeur", "developpeuse", "ingenieur", "stage", "alternance",
            "apprenti", "confirme", "charge", "responsable", "technicien");

    private static final List<String> SPANISH_MARKERS = List.of(
            "desarrollador", "desarrolladora", "programador", "programadora", "practicante", "analista",
            "ingeniero", "ingeniera", "de ia", "aplicada");

    private static final List<String> PERU = List.of("peru", "lima", "arequipa", "trujillo", "cusco");

    private LanguagePicker() {
    }

    public static LetterLanguage pick(Offer offer) {
        String title = TextNormalizer.normalize(offer.getTitle() == null ? "" : offer.getTitle());
        if (containsAny(title, SPANISH_MARKERS)) {
            return LetterLanguage.ES;
        }
        if (containsAny(title, FRENCH_MARKERS)) {
            return LetterLanguage.FR;
        }
        if (isPeru(offer)) {
            return LetterLanguage.ES;
        }
        String location = TextNormalizer.normalize(offer.getLocation() == null ? "" : offer.getLocation());
        if (location.contains("france") || location.matches(".*\\(\\d{2}\\).*") || location.contains("toulouse")) {
            return LetterLanguage.FR;
        }
        return LetterLanguage.EN;
    }

    public static boolean isPeru(Offer offer) {
        String location = TextNormalizer.normalize(offer.getLocation() == null ? "" : offer.getLocation());
        return containsAny(location, PERU);
    }

    private static boolean containsAny(String normalizedText, List<String> terms) {
        return terms.stream().anyMatch(t -> TextNormalizer.containsTerm(normalizedText, t));
    }
}
