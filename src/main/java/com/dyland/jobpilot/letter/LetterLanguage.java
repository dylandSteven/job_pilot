package com.dyland.jobpilot.letter;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Language of a letter. Stored as the lowercase code ("fr") because the table has
 * CHECK (language IN ('fr', 'es', 'en')). @Enumerated(STRING) would write "FR" and break that check,
 * so a converter maps the enum to its code instead.
 */
public enum LetterLanguage {
    FR("fr", "French"),
    ES("es", "Spanish"),
    EN("en", "English");

    private final String code;
    private final String displayName;

    LetterLanguage(String code, String displayName) {
        this.code = code;
        this.displayName = displayName;
    }

    public String code() {
        return code;
    }

    /** Name given to the model in the prompt ("Write the letter in French"). */
    public String displayName() {
        return displayName;
    }

    public static LetterLanguage fromCode(String code) {
        for (LetterLanguage l : values()) {
            if (l.code.equalsIgnoreCase(code)) {
                return l;
            }
        }
        throw new IllegalArgumentException("Unknown letter language: " + code);
    }

    /** autoApply: every LetterLanguage field in an entity is stored with this converter. */
    @Converter(autoApply = true)
    public static class DbConverter implements AttributeConverter<LetterLanguage, String> {
        @Override
        public String convertToDatabaseColumn(LetterLanguage language) {
            return language == null ? null : language.code;
        }

        @Override
        public LetterLanguage convertToEntityAttribute(String code) {
            return code == null ? null : fromCode(code);
        }
    }
}
