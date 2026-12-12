package com.dyland.jobpilot.letter;

import com.dyland.jobpilot.filter.TextNormalizer;

import java.util.List;

/**
 * Checks a generated letter for words the prompt forbids. The prompt asks the model to avoid them,
 * but a local model doesn't always obey; code checks every letter.
 *
 * <p>Terms are compared without accents and as whole words ("expert" does not match "expertise").
 * A warning is not always an error ("maîtrise de l'anglais" can be fine): it tells you where to look.
 */
public final class LetterLint {

    /** Overstated verbs: they turn "worked on" into "mastered" or "managed". */
    private static final List<String> OVERSTATEMENTS = List.of(
            // French
            "maitriser", "je maitrise", "ma maitrise de", "j'ai gere", "gere des projets", "expert", "experte", "expertise pointue",
            // Spanish
            "dominar", "domino", "gestione", "experto", "experta",
            // English
            "mastered", "mastery", "managed", "expert in");

    /** Praise for a company we know nothing about. */
    private static final List<String> COMPANY_PRAISE = List.of(
            "votre engagement", "votre entreprise est", "acteur majeur", "leader du", "leader dans", "reference dans",
            "transformation numerique", "infrastructures critiques", "environnements techniques varies",
            "su compromiso", "lider en", "empresa lider",
            "your commitment", "leader in", "industry leader");

    /** Things that must never be in a letter for this candidate. */
    private static final List<String> FALSE_CLAIMS = List.of(
            "francais courant", "parle couramment", "bilingue francais",   // French is A2
            "reubicarme", "mudarme a peru", "relocate to peru");           // not moving back to Peru

    private LetterLint() {
    }

    /** Forbidden terms found in the letter, empty if it's clean. */
    public static List<String> check(String body) {
        String text = TextNormalizer.normalize(body == null ? "" : body);
        List<String> found = new java.util.ArrayList<>();
        for (List<String> terms : List.of(OVERSTATEMENTS, COMPANY_PRAISE, FALSE_CLAIMS)) {
            for (String term : terms) {
                if (TextNormalizer.containsTerm(text, term)) {
                    found.add(term);
                }
            }
        }
        if (text.contains("[") && text.contains("]")) {
            found.add("placeholder [...]");
        }
        return found;
    }
}
