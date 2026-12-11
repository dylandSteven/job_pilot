package com.dyland.jobpilot.filter;

import com.dyland.jobpilot.offer.ContractType;

import java.util.List;
import java.util.Set;

/** In-memory form of rules.yaml. */
public record FilterRules(
        List<String> includeKeywords,
        List<String> excludeKeywords,
        List<String> blockedCompanies,
        Set<ContractType> allowedContracts,
        List<String> allowedLocations) {

    public FilterRules {
        includeKeywords = includeKeywords == null ? List.of() : List.copyOf(includeKeywords);
        excludeKeywords = excludeKeywords == null ? List.of() : List.copyOf(excludeKeywords);
        blockedCompanies = blockedCompanies == null ? List.of() : List.copyOf(blockedCompanies);
        allowedContracts = allowedContracts == null ? Set.of() : Set.copyOf(allowedContracts);
        allowedLocations = allowedLocations == null ? List.of() : List.copyOf(allowedLocations);
    }

    public static FilterRules empty() {
        return new FilterRules(null, null, null, null, null);
    }
}
