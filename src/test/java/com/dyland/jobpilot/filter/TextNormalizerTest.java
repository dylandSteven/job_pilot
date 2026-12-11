package com.dyland.jobpilot.filter;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TextNormalizerTest {

    @Test
    void stripsAccentsAndCase() {
        assertThat(TextNormalizer.normalize("  Télétravail  PARTIEL ")).isEqualTo("teletravail partiel");
    }

    @Test
    void matchesWholeWordsOnly() {
        String text = TextNormalizer.normalize("Développeur JavaScript, envoi par mail");
        assertThat(TextNormalizer.containsTerm(text, "java")).isFalse();
        assertThat(TextNormalizer.containsTerm(text, "ai")).isFalse();
        assertThat(TextNormalizer.containsTerm(text, "javascript")).isTrue();
        assertThat(TextNormalizer.containsTerm(text, "Développeur")).isTrue();
    }

    @Test
    void matchesPhrasesAndPunctuatedTerms() {
        String text = TextNormalizer.normalize("Toulouse (31) - Remote Spain only");
        assertThat(TextNormalizer.containsTerm(text, "(31)")).isTrue();
        assertThat(TextNormalizer.containsTerm(text, "remote spain only")).isTrue();
    }
}
