package com.dyland.jobpilot.filter;

import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.ingest.ParsedOffer;
import com.dyland.jobpilot.offer.ContractType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.assertj.core.api.Assertions.assertThat;

/** Editing rules.yaml takes effect without restarting the app. */
class RuleFilterReloadTest {

    @Test
    void reloadsRulesWhenTheFileChanges(@TempDir Path dir) throws Exception {
        Path rules = dir.resolve("rules.yaml");
        Files.writeString(rules, "blocked-companies: []\n");
        RuleFilter filter = RuleFilter.fromFile(rules);
        ParsedOffer offer = new ParsedOffer(OfferSource.INDEED, "Développeur Java", "ISCOD", "Toulouse",
                ContractType.ALTERNANCE, "https://example.com", "");

        assertThat(filter.evaluate(offer).passed()).isTrue();

        Files.writeString(rules, "blocked-companies: [iscod]\n");
        // Make sure the modification time differs even on fast file systems.
        Files.setLastModifiedTime(rules, FileTime.fromMillis(System.currentTimeMillis() + 5_000));

        assertThat(filter.evaluate(offer).passed()).isFalse();
    }
}
