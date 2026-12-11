package com.dyland.jobpilot.filter;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Lowercases, strips accents and collapses whitespace so rules match "Télétravail" and "teletravail" alike. */
public final class TextNormalizer {

    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private TextNormalizer() {
    }

    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        String noAccents = DIACRITICS.matcher(decomposed).replaceAll("");
        String unified = noAccents.replace('’', '\'').replace(' ', ' ');
        return SPACES.matcher(unified.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }

    /**
     * True when {@code keyword} appears in {@code normalizedText} as a whole word or phrase,
     * so "ai" does not match "mail" and "java" does not match "javascript".
     */
    public static boolean containsTerm(String normalizedText, String keyword) {
        String term = normalize(keyword);
        if (term.isEmpty()) {
            return false;
        }
        Pattern p = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(term) + "(?![\\p{L}\\p{N}])");
        return p.matcher(normalizedText).find();
    }
}
