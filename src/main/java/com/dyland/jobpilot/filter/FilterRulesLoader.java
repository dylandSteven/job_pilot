package com.dyland.jobpilot.filter;

import com.dyland.jobpilot.offer.ContractType;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Reads rules.yaml into {@link FilterRules}. */
public final class FilterRulesLoader {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    private FilterRulesLoader() {
    }

    public static FilterRules load(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read rules file " + file.toAbsolutePath(), e);
        }
    }

    public static FilterRules load(InputStream in) throws IOException {
        RulesYaml y = YAML.readValue(in, RulesYaml.class);
        if (y == null) {
            return FilterRules.empty();
        }
        return new FilterRules(y.includeKeywords, y.excludeKeywords, y.blockedCompanies, y.allowedContracts,
                y.allowedLocations, y.franceLocations, y.anywhereInFranceContracts, y.remoteOnlyLocations);
    }

    static final class RulesYaml {
        @JsonProperty("include-keywords")
        public List<String> includeKeywords;
        @JsonProperty("exclude-keywords")
        public List<String> excludeKeywords;
        @JsonProperty("blocked-companies")
        public List<String> blockedCompanies;
        @JsonProperty("allowed-contracts")
        public Set<ContractType> allowedContracts;
        @JsonProperty("allowed-locations")
        public List<String> allowedLocations;
        @JsonProperty("france-locations")
        public List<String> franceLocations;
        @JsonProperty("anywhere-in-france-contracts")
        public Set<ContractType> anywhereInFranceContracts;
        @JsonProperty("remote-only-locations")
        public List<String> remoteOnlyLocations;
    }
}
