package com.dyland.jobpilot.offer;

import com.dyland.jobpilot.filter.TextNormalizer;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Guesses the contract type from free text. Order matters: the first match wins. */
public final class ContractDetector {

    private static final Map<ContractType, List<String>> TERMS = new LinkedHashMap<>();

    static {
        TERMS.put(ContractType.ALTERNANCE, List.of("alternance", "apprentissage", "apprenti", "contrat de professionnalisation", "work-study"));
        TERMS.put(ContractType.STAGE, List.of("stage", "stagiaire", "internship", "intern"));
        TERMS.put(ContractType.FREELANCE, List.of("freelance", "independant", "contractor", "portage salarial"));
        TERMS.put(ContractType.INTERIM, List.of("interim", "travail temporaire", "mission interim"));
        TERMS.put(ContractType.CDD, List.of("cdd", "contrat a duree determinee", "fixed-term"));
        TERMS.put(ContractType.CDI, List.of("cdi", "contrat a duree indeterminee", "permanent", "full-time permanent"));
    }

    private ContractDetector() {
    }

    public static ContractType detect(String... texts) {
        String all = TextNormalizer.normalize(String.join(" ", java.util.Arrays.stream(texts)
                .map(t -> t == null ? "" : t).toList()));
        for (Map.Entry<ContractType, List<String>> e : TERMS.entrySet()) {
            for (String term : e.getValue()) {
                if (TextNormalizer.containsTerm(all, term)) {
                    return e.getKey();
                }
            }
        }
        return ContractType.UNKNOWN;
    }
}
