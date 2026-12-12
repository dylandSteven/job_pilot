package com.dyland.jobpilot.filter;

import com.dyland.jobpilot.offer.ContractType;

import java.util.List;
import java.util.Set;

/**
 * In-memory form of rules.yaml.
 *
 * @param allowedLocations              accepted for any contract (Toulouse area, remote France, Peru)
 * @param franceLocations               extra words meaning "somewhere in France" (cities, regions);
 *                                      a department "(13)" or a postcode "13002" also counts
 * @param anywhereInFranceContracts     contracts accepted anywhere in France (e.g. STAGE)
 * @param remoteOnlyLocations           places accepted only when the offer is remote (e.g. Peru)
 */
public record FilterRules(
        List<String> includeKeywords,
        List<String> excludeKeywords,
        List<String> blockedCompanies,
        Set<ContractType> allowedContracts,
        List<String> allowedLocations,
        List<String> franceLocations,
        Set<ContractType> anywhereInFranceContracts,
        List<String> remoteOnlyLocations) {

    public FilterRules {
        includeKeywords = includeKeywords == null ? List.of() : List.copyOf(includeKeywords);
        excludeKeywords = excludeKeywords == null ? List.of() : List.copyOf(excludeKeywords);
        blockedCompanies = blockedCompanies == null ? List.of() : List.copyOf(blockedCompanies);
        allowedContracts = allowedContracts == null ? Set.of() : Set.copyOf(allowedContracts);
        allowedLocations = allowedLocations == null ? List.of() : List.copyOf(allowedLocations);
        franceLocations = franceLocations == null ? List.of() : List.copyOf(franceLocations);
        anywhereInFranceContracts = anywhereInFranceContracts == null ? Set.of() : Set.copyOf(anywhereInFranceContracts);
        remoteOnlyLocations = remoteOnlyLocations == null ? List.of() : List.copyOf(remoteOnlyLocations);
    }

    public static FilterRules empty() {
        return new FilterRules(null, null, null, null, null, null, null, null);
    }
}
