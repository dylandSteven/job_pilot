package com.dyland.jobpilot.apply;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Your standing answers to recurring application questions (application.yml, jobpilot.apply.answers.*).
 * They are YOUR statements: JobPilot only repeats them. Empty = the filler leaves the question to you.
 *
 * <pre>
 * jobpilot:
 *   apply:
 *     answers:
 *       work-authorized: "Oui"        # "Etes-vous autorisé(e) à travailler pour le pays…"
 *       disability: "Non"             # "J’ai un handicap pour lequel…"
 *       gender-data-consent: ""       # consent to process your gender (voluntary); "Oui" also answers the gender
 *       whatsapp: "Non"               # "Acceptez-vous d'être contacté(e) via WhatsApp ?"
 *       notifications: true           # new-job notifications + career opportunities boxes
 * </pre>
 */
@ConfigurationProperties(prefix = "jobpilot.apply.answers")
public record CandidateAnswers(
        @DefaultValue("") String workAuthorized,
        @DefaultValue("") String disability,
        @DefaultValue("") String genderDataConsent,
        @DefaultValue("") String whatsapp,
        @DefaultValue("false") boolean notifications) {
}
