package com.dyland.jobpilot.apply;

import com.dyland.jobpilot.apply.ThalesFormFiller.ApplicantInfo;
import com.dyland.jobpilot.config.JobPilotProperties;
import com.dyland.jobpilot.letter.Letter;
import com.dyland.jobpilot.letter.LetterPdf;
import com.dyland.jobpilot.letter.LetterRepository;
import com.dyland.jobpilot.letter.LetterStatus;
import com.dyland.jobpilot.llm.LlmRequest;
import com.dyland.jobpilot.llm.LlmResponse;
import com.dyland.jobpilot.llm.LlmRouter;
import com.dyland.jobpilot.llm.LlmTier;
import com.dyland.jobpilot.offer.ApplicationService;
import com.dyland.jobpilot.offer.ApplicationStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Frame;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.SelectOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Generic filler for application forms JobPilot has no dedicated filler for (27/12/2026).
 *
 * <ol>
 *   <li>Opens the page; if it only shows the offer, clicks its own apply button ("Postuler", "Apply"...).</li>
 *   <li>Reads every visible field (label, type, options), in the page and in its frames.</li>
 *   <li>Asks the local model which value goes in each field, using ONLY profile.yaml and your standing answers.
 *       Unknown = left empty.</li>
 *   <li>Fills, uploads the CV and the letter PDF, puts the letter text in a "motivation/message" box, and outlines
 *       in red the required fields it left empty. Then it STOPS: you check and submit.</li>
 * </ol>
 * Never: submit, passwords, account creation, consent/CGU boxes, LinkedIn, sites that block bots.
 */
@Component
public class AiFormFiller {

    private static final Logger log = LoggerFactory.getLogger(AiFormFiller.class);

    private static final Pattern APPLY_BUTTON = Pattern.compile(
            "^\\s*(postuler|je postule|candidater|apply|apply now|apply for this job|postuler maintenant|"
                    + "postuler à cette offre|postuler a cette offre|postula|postularme|envoyer ma candidature)\\b.*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern THIRD_PARTY = Pattern.compile("linkedin|indeed|google|facebook|apple", Pattern.CASE_INSENSITIVE);
    /** Boxes the candidate must tick himself. */
    private static final Pattern CONSENT = Pattern.compile(
            "cgu|conditions|consent|j'accepte|accepte|politique|privacy|rgpd|gdpr|donnees personnelles|newsletter|terms",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LETTER_BOX = Pattern.compile("motivation|cover|lettre|message|presentation", Pattern.CASE_INSENSITIVE);
    private static final Pattern LETTER_FILE = Pattern.compile("lettre|cover|motivation", Pattern.CASE_INSENSITIVE);
    private static final Pattern SENT = Pattern.compile(
            "candidature (a bien ete|a ete) (envoyee|recue|transmise)|merci pour votre candidature|merci de votre candidature|"
                    + "votre candidature a bien|application (has been|was) (received|submitted|sent)|thank you for (applying|your application)|"
                    + "hemos recibido tu postulacion|gracias por postular", Pattern.CASE_INSENSITIVE);

    private static final String ANSWER_SCHEMA = """
            {"type":"object","properties":{"answers":{"type":"array","items":{"type":"object",
             "properties":{"id":{"type":"string"},"value":{"type":"string"}},"required":["id","value"]}}},
             "required":["answers"]}
            """;

    /** Collects fields of one frame and tags them with data-jp-id (prefix = frame index). */
    private static final String COLLECT_JS = """
            (prefix) => {
              const vis = el => { const r = el.getBoundingClientRect(); const s = getComputedStyle(el);
                return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none'; };
              const txt = el => (el ? (el.innerText || el.textContent || '') : '').replace(/\\s+/g, ' ').trim();
              const labelOf = el => {
                if (el.labels && el.labels.length) return txt(el.labels[0]);
                const al = el.getAttribute('aria-label'); if (al) return al.trim();
                const lb = el.getAttribute('aria-labelledby');
                if (lb) return lb.split(' ').map(i => txt(document.getElementById(i))).join(' ').trim();
                let p = el.parentElement;
                for (let k = 0; p && k < 4; k++, p = p.parentElement) {
                  const t = txt(p); if (t && t.length < 160) return t;
                }
                return el.getAttribute('placeholder') || el.getAttribute('name') || '';
              };
              const out = []; const radios = {};
              window.__jpN = window.__jpN || 0;   // ids stay unique across passes (multi-step forms)
              for (const el of document.querySelectorAll('input, select, textarea')) {
                if (el.hasAttribute('data-jp-id')) continue;   // already seen in an earlier pass
                const type = (el.getAttribute('type') || el.tagName).toLowerCase();
                // Search-as-you-type dropdowns (Workday "selectinput", placeholder "Search"): typing doesn't select
                if (el.getAttribute('data-uxi-widget-type') === 'selectinput' || el.getAttribute('role') === 'combobox'
                    || (el.getAttribute('placeholder') || '').toLowerCase() === 'search') continue;
                if (['hidden','submit','button','reset','image','password','search'].includes(type)) continue;
                if (type !== 'file' && !vis(el)) continue;
                const id = prefix + '-' + (window.__jpN++);
                el.setAttribute('data-jp-id', id);
                const f = { id, type, label: labelOf(el).slice(0, 160), required: el.required || el.getAttribute('aria-required') === 'true',
                            value: (type === 'checkbox' || type === 'radio') ? String(el.checked) : (el.value || '') };
                if (el.tagName === 'SELECT') { f.type = 'select'; f.options = [...el.options].map(o => o.text.trim()).filter(t => t); }
                if (type === 'radio') {
                  const g = el.getAttribute('name') || id;
                  const optLabel = el.labels && el.labels.length ? txt(el.labels[0]) : (el.value || '');
                  if (!radios[g]) { let p = el.closest('fieldset'); const legend = p ? txt(p.querySelector('legend')) : '';
                    radios[g] = { id, type: 'radio', name: g, label: (legend || labelOf(el)).slice(0, 160), options: [], required: f.required, value: '' };
                    out.push(radios[g]); }
                  radios[g].options.push(optLabel);
                  if (el.checked) radios[g].value = optLabel;
                  continue;
                }
                out.push(f);
              }
              return out;
            }
            """;

    private final BrowserSession browser;
    private final ApplicantInfo me;
    private final ApplicationService applications;
    private final LetterRepository letters;
    private final LlmRouter llm;
    private final CandidateAnswers answers;
    private final Path profileFile;
    private final Path letterDir;
    private final String internshipSalary;
    private final ObjectMapper json = new ObjectMapper();
    /** Where the current offer was found (set per run, browser thread only). */
    private String foundOn;

    public AiFormFiller(BrowserSession browser, ApplicantInfo me, ApplicationService applications, LetterRepository letters,
                        LlmRouter llm, CandidateAnswers answers, JobPilotProperties properties,
                        @Value("${jobpilot.apply.letter-dir:${user.home}/.jobpilot/letters}") String letterDir,
                        @Value("${jobpilot.apply.internship-salary:}") String internshipSalary) {
        this.browser = browser;
        this.me = me;
        this.applications = applications;
        this.letters = letters;
        this.llm = llm;
        this.answers = answers;
        this.profileFile = Path.of(properties.profileFile() == null ? "config/profile.yaml" : properties.profileFile());
        this.letterDir = Path.of(letterDir);
        this.internshipSalary = internshipSalary;
    }

    /** Checks the inputs now (so the caller gets an error at once), then fills in the background. */
    public void start(String url, Long offerId, Long letterId, String jobTitle, String company, boolean internship) {
        start(url, offerId, letterId, jobTitle, company, internship, null);
    }

    /** source = where you found the offer ("LinkedIn", "Hellowork"...), for "Où avez-vous vu l'annonce ?" questions. */
    public void start(String url, Long offerId, Long letterId, String jobTitle, String company, boolean internship,
                      String source) {
        if (url == null || !url.startsWith("http")) {
            throw new IllegalArgumentException("Not a URL: " + url);
        }
        if (url.contains("linkedin.com")) {
            throw new IllegalArgumentException("LinkedIn is never automated: open it in your browser, click Apply, "
                    + "and paste the company page's address instead.");
        }
        Letter letter = null;
        Path letterPdf = null;
        if (letterId != null) {
            letter = letters.findByIdWithOffer(letterId).orElseThrow(() -> new IllegalArgumentException("No letter " + letterId));
            if (letter.getStatus() != LetterStatus.APPROVED) {
                throw new IllegalArgumentException("Letter " + letterId + " is " + letter.getStatus() + ": approve it first.");
            }
            try {
                letterPdf = LetterPdf.write(letter, letterDir);
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }
        String profile;
        try {
            profile = Files.readString(profileFile);
        } catch (IOException e) {
            throw new IllegalStateException("Can't read " + profileFile + ": " + e.getMessage(), e);
        }
        String letterText = letter == null ? null : HelloworkFormFiller.asMessage(letter.getBody());
        Path pdf = letterPdf;
        Letter l = letter;
        browser.runInBackground(() -> {
            foundOn = source;
            fill(url, offerId, l, pdf, letterText, profile, jobTitle, company, internship);
        });
    }

    private void fill(String url, Long offerId, Letter letter, Path letterPdf, String letterText, String profile,
                      String jobTitle, String company, boolean internship) {
        log.info("AI: start {} (offer {})", host(url), offerId);
        Set<Page> older = new HashSet<>(browser.context().pages());   // tabs of other applications: not watched
        Page page = browser.context().newPage();
        page.navigate(url);
        browser.front(page);
        page.waitForLoadState();
        page.waitForTimeout(2500);

        if (ExpiredOffer.says(page)) {
            if (offerId != null) {
                applications.changeStatus(offerId, ApplicationStatus.EXPIRED, "AI filler: offer no longer available");
            }
            log.info("AI: offer {} is no longer available: marked EXPIRED.", offerId);
            page.close();
            return;
        }
        if (SuccessFactorsFormFiller.isBotBlock(page)) {
            log.warn("AI: {} blocks automated browsers. Apply by hand in your own browser.", host(url));
            Notifier.needsYou("This site blocks the bot: apply by hand.");
            return;
        }
        page = openFormIfNeeded(page);

        RunCtx ctx = new RunCtx(letterPdf, letterText, profile, jobTitle, company, internship);
        if (fillPass(page, ctx) == 0) {
            Notifier.needsYou("No form yet: sign in or click Apply yourself, I fill each step as it appears.");
            log.info("AI: no form on this page yet. Sign in / click 'Apply' yourself (never a password from me): "
                    + "I watch the tab and fill every new step as it shows up.");
        }
        watch(page, older, offerId, letter, ctx);
    }

    /**
     * Fills the fields of the page as it is now (no navigation, no upload), for multi-step forms driven by another
     * filler (Thales French form, 27/12/2026). Returns how many fields it filled. Runs on the browser thread.
     */
    public int fillStep(Page page, String jobTitle, String company, boolean internship) {
        String profile;
        try {
            profile = Files.readString(profileFile);
        } catch (IOException e) {
            log.warn("AI: can't read {}: {}", profileFile, e.getMessage());
            return 0;
        }
        List<Field> forModel = collect(page).stream()
                .filter(f -> !f.type.equals("file") && !f.filled)
                .filter(f -> !(f.type.equals("checkbox") && CONSENT.matcher(norm(f.label)).find()))
                .toList();
        if (forModel.isEmpty()) {
            return 0;
        }
        Map<String, String> values = ask(forModel, profile, jobTitle, company, internship);
        int filled = 0;
        for (Field f : forModel) {
            String v = values.get(f.id);
            if (v != null && !v.isBlank() && apply(page, f, v)) {
                f.filled = true;
                filled++;
            }
        }
        log.info("AI: step filled: {} of {} empty fields.", filled, forModel.size());
        return filled;
    }

    /** What one application needs for every step. */
    private record RunCtx(Path letterPdf, String letterText, String profile, String jobTitle, String company,
                          boolean internship) {
    }

    /**
     * Fills the fields that appeared since the last pass (all of them the first time). Returns how many fields
     * were found. Multi-step forms (Workday, Thales, BPCE sections) get one pass per step.
     */
    private int fillPass(Page page, RunCtx ctx) {
        List<Field> fields = collect(page);
        long visible = fields.stream().filter(f -> !f.type.equals("file")).count();
        if (visible == 0 && fields.stream().noneMatch(f -> f.type.equals("file"))) {
            return 0;
        }
        log.info("AI: {} new fields on {}.", fields.size(), host(page.url()));
        uploadFiles(page, fields, ctx.letterPdf());
        int byLetter = fillLetterBox(page, fields, ctx.letterText());
        List<Field> forModel = fields.stream()
                .filter(f -> !f.type.equals("file") && !f.filled)
                .filter(f -> !(f.type.equals("checkbox") && CONSENT.matcher(norm(f.label)).find()))
                .toList();
        Map<String, String> values = forModel.isEmpty() ? Map.of()
                : ask(forModel, ctx.profile(), ctx.jobTitle(), ctx.company(), ctx.internship());
        int filled = 0;
        for (Field f : forModel) {
            String v = values.get(f.id);
            if (v != null && !v.isBlank() && apply(page, f, v)) {
                f.filled = true;
                filled++;
            }
        }
        int missing = outlineMissing(page, fields);
        log.info("AI: filled {} fields{}; {} required field(s) left for you (red). Consents and search dropdowns "
                + "are yours. Check, then continue / submit yourself.", filled, byLetter > 0 ? " + the letter text" : "",
                missing);
        Notifier.ready("Step filled by AI: check it, then continue.");
        return fields.size();
    }

    /** The offer page often shows a "Postuler" button before the form. Click it once, follow a new tab. */
    private Page openFormIfNeeded(Page page) {
        // Count without tagging (collect() tags fields, and tagged fields are skipped by the next pass).
        Object visible = page.evaluate("() => [...document.querySelectorAll('input, select, textarea')].filter(el => {"
                + " const t = (el.getAttribute('type') || el.tagName).toLowerCase();"
                + " if (['hidden','submit','button','reset','image','file','search'].includes(t)) return false;"
                + " const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0; }).length");
        if (visible instanceof Number n && n.intValue() >= 2) {
            return page;
        }
        Locator buttons = page.locator("button, a, [role=button], input[type=submit]").locator("visible=true");
        int n = Math.min(buttons.count(), 200);
        for (int i = 0; i < n; i++) {
            Locator b = buttons.nth(i);
            String t;
            try {
                t = b.innerText().trim();
                if (t.isEmpty()) {
                    t = b.getAttribute("value") == null ? "" : b.getAttribute("value");
                }
            } catch (RuntimeException e) {
                continue;
            }
            if (!APPLY_BUTTON.matcher(t).matches() || THIRD_PARTY.matcher(t).find()) {
                continue;
            }
            Set<Page> before = new HashSet<>(page.context().pages());
            try {
                b.click(new Locator.ClickOptions().setTimeout(5000));
            } catch (RuntimeException e) {
                continue;
            }
            page.waitForTimeout(3000);
            for (Page p : page.context().pages()) {
                if (!before.contains(p)) {
                    log.info("AI: '{}' opened a new tab ({}).", t, host(p.url()));
                    browser.front(p);
                    p.waitForLoadState();
                    p.waitForTimeout(2000);
                    return p;
                }
            }
            log.info("AI: clicked '{}'.", t);
            return page;
        }
        return page;
    }

    private List<Field> collect(Page page) {
        List<Field> all = new ArrayList<>();
        List<Frame> frames = page.frames();
        for (int i = 0; i < frames.size(); i++) {
            Frame frame = frames.get(i);
            try {
                Object raw = frame.evaluate(COLLECT_JS, "f" + i);
                JsonNode arr = json.valueToTree(raw);
                for (JsonNode n : arr) {
                    Field f = new Field();
                    f.frame = frame;
                    f.id = n.path("id").asText();
                    f.type = n.path("type").asText();
                    f.label = n.path("label").asText();
                    f.required = n.path("required").asBoolean();
                    f.name = n.path("name").asText(null);
                    String v = n.path("value").asText("");
                    f.filled = f.type.equals("checkbox") ? v.equals("true") : !v.isBlank() && !v.equals("false");
                    for (JsonNode o : n.path("options")) {
                        f.options.add(o.asText());
                    }
                    all.add(f);
                }
            } catch (RuntimeException e) {
                // cross-origin or detached frame: skip it
            }
        }
        return all;
    }

    private void uploadFiles(Page page, List<Field> fields, Path letterPdf) {
        boolean cvDone = false;
        for (Field f : fields) {
            if (!f.type.equals("file")) {
                continue;
            }
            boolean letterSlot = LETTER_FILE.matcher(norm(f.label)).find();
            Path file = letterSlot ? letterPdf : (cvDone ? null : me.cvFile());
            if (file == null) {
                continue;
            }
            try {
                f.frame.locator("[data-jp-id='" + f.id + "']").setInputFiles(file);
                f.filled = true;
                if (!letterSlot) {
                    cvDone = true;
                }
                log.info("AI: {} uploaded ({}).", letterSlot ? "letter" : "CV", file.getFileName());
            } catch (RuntimeException e) {
                log.info("AI: upload into '{}' failed: add the {} yourself.", f.label, letterSlot ? "letter" : "CV");
            }
        }
    }

    private int fillLetterBox(Page page, List<Field> fields, String letterText) {
        if (letterText == null) {
            return 0;
        }
        for (Field f : fields) {
            if (f.type.equals("textarea") && !f.filled && LETTER_BOX.matcher(norm(f.label)).find()) {
                try {
                    f.frame.locator("[data-jp-id='" + f.id + "']").fill(letterText);
                    f.filled = true;
                    return 1;
                } catch (RuntimeException e) {
                    log.info("AI: couldn't write the letter into '{}'.", f.label);
                }
            }
        }
        return 0;
    }

    private Map<String, String> ask(List<Field> fields, String profile, String jobTitle, String company, boolean internship) {
        StringBuilder list = new StringBuilder();
        for (Field f : fields) {
            list.append("- id=").append(f.id).append(" | type=").append(f.type)
                    .append(f.required ? " | required" : "").append(" | label: ").append(f.label);
            if (!f.options.isEmpty()) {
                list.append(" | options: ").append(String.join(" ; ", f.options.subList(0, Math.min(40, f.options.size()))));
            }
            list.append('\n');
        }
        String system = """
                You fill a job application form for the candidate. Rules:
                - Use ONLY the facts in the candidate profile and the standing answers. Never invent anything.
                - If the profile does not give the answer, return "" (empty) for that field. Empty is always allowed.
                - For select and radio fields, the value must be EXACTLY one of the listed options, or "".
                - For checkbox fields, answer "true" or "". Never tick consent, terms, privacy or newsletter boxes.
                - Dates as written in the profile. Phone as given in the standing answers.
                - No salary unless a standing answer gives one.
                Answer with JSON only: {"answers":[{"id":"...","value":"..."}]}
                """;
        String user = """
                === JOB ===
                %s at %s (%s)

                === STANDING ANSWERS ===
                First name: %s
                Last name: %s
                Email: %s
                Phone: %s
                Postal code: %s
                City: Toulouse, France
                School: %s
                Current diploma: %s
                Internship start date: %s
                Authorized to work in France: %s
                Disability: %s
                Expected internship salary (monthly, EUR): %s
                Portfolio / personal website: %s
                Where I found this offer (for "which site / how did you hear about us"): %s
                Phone digits only, French format, no "+": %s

                === CANDIDATE PROFILE ===
                %s

                === FORM FIELDS ===
                %s
                """.formatted(nz(jobTitle), nz(company), internship ? "internship" : "job",
                me.givenName(), me.familyName(), me.email(), me.phone(), me.postalCode(), me.school(), me.diploma(),
                internship ? me.internshipStart() : "", nz(answers.workAuthorized()), nz(answers.disability()),
                internship ? nz(internshipSalary) : "", nz(me.portfolio()), nz(foundOn), frenchPhone(me.phone()), profile, list);
        try {
            LlmResponse r = llm.complete(new LlmRequest(system, user, LlmTier.LOCAL, ANSWER_SCHEMA, 2000));
            String text = r.text().strip().replaceAll("^```[a-z]*\\s*", "").replaceAll("\\s*```$", "");
            Map<String, String> out = new LinkedHashMap<>();
            for (JsonNode a : json.readTree(text).path("answers")) {
                out.put(a.path("id").asText(), a.path("value").asText(""));
            }
            log.info("AI: the model answered {} of {} fields ({} ms).", out.values().stream().filter(v -> !v.isBlank()).count(),
                    fields.size(), r.durationMs());
            return out;
        } catch (Exception e) {
            log.warn("AI: the model's answer couldn't be used ({}). Fill the fields yourself.", e.getMessage());
            return Map.of();
        }
    }

    private boolean apply(Page page, Field f, String value) {
        try {
            switch (f.type) {
                case "select" -> {
                    if (!f.options.contains(value)) {
                        return false;
                    }
                    f.frame.locator("[data-jp-id='" + f.id + "']").selectOption(new SelectOption().setLabel(value));
                }
                case "radio" -> {
                    if (!f.options.contains(value)) {
                        return false;
                    }
                    Locator group = f.frame.locator("input[type=radio][name='" + f.name + "']");
                    for (int i = 0; i < group.count(); i++) {
                        Locator r = group.nth(i);
                        String lbl = (String) r.evaluate("el => el.labels && el.labels.length ? el.labels[0].innerText.trim() : el.value");
                        if (value.equals(lbl == null ? "" : lbl.replaceAll("\\s+", " "))) {
                            r.check(new Locator.CheckOptions().setForce(true));
                            return true;
                        }
                    }
                    return false;
                }
                case "checkbox" -> {
                    if (!value.equalsIgnoreCase("true") || CONSENT.matcher(norm(f.label)).find()) {
                        return false;
                    }
                    f.frame.locator("[data-jp-id='" + f.id + "']").check(new Locator.CheckOptions().setForce(true));
                }
                default -> f.frame.locator("[data-jp-id='" + f.id + "']").fill(phoneSafe(f, value));
            }
            return true;
        } catch (RuntimeException e) {
            log.info("AI: couldn't fill '{}' ({}).", f.label, e.getMessage() == null ? "" : e.getMessage().lines().findFirst().orElse(""));
            return false;
        }
    }

    private int outlineMissing(Page page, List<Field> fields) {
        int missing = 0;
        for (Field f : fields) {
            if (f.required && !f.filled) {
                missing++;
                try {
                    f.frame.locator("[data-jp-id='" + f.id + "']").first()
                            .evaluate("el => { el.style.outline = '3px solid red'; el.style.outlineOffset = '2px'; }");
                } catch (RuntimeException ignored) {
                    // hidden file input etc.
                }
                log.info("AI: left for you: '{}'.", f.label);
            }
        }
        return missing;
    }

    /** Marks the offer APPLIED when a thank-you text shows; closing the tab ends it without marking. Up to 60 min. */
    private void watch(Page page, Set<Page> older, Long offerId, Letter letter, RunCtx ctx) {
        long end = System.currentTimeMillis() + 60 * 60_000L;
        while (System.currentTimeMillis() < end) {
            try {
                if (page.isClosed()) {
                    log.info("AI: tab closed; offer {} not marked.", offerId);
                    return;
                }
                for (Page p : page.context().pages()) {
                    if (!older.contains(p) && !p.isClosed() && SENT.matcher(norm(p.locator("body").innerText())).find()) {
                        if (offerId != null) {
                            applications.markApplied(offerId, null, "AI filler: confirmation shown on " + host(p.url()));
                        }
                        if (letter != null) {
                            letters.findByIdWithOffer(letter.getId()).ifPresent(l -> {
                                if (l.getStatus() == LetterStatus.APPROVED) {
                                    l.markSent();
                                    letters.save(l);
                                }
                            });
                        }
                        log.info("AI: application sent: offer {} marked APPLIED.", offerId);
                        return;
                    }
                }
                // New step / page (after your login, "Suivant", Workday's next page, a tab it opened): fill it too.
                for (Page p : page.context().pages()) {
                    if (!older.contains(p) && !p.isClosed()) {
                        fillPass(p, ctx);
                    }
                }
                page.waitForTimeout(3000);
            } catch (RuntimeException e) {
                log.info("AI: tab closed; offer {} not marked.", offerId);
                return;
            }
        }
    }

    /**
     * 29/12/2026 (BPCE / Lumesse): "+33759362668" was refused ("6 à 15 chiffres... caractères numériques, espaces,
     * tirets") because the country code is a separate dropdown. Phone fields get the French national number
     * ("0759362668"), which every French form accepts with or without a country dropdown.
     */
    static String phoneSafe(Field f, String value) {
        boolean phoneField = PHONE_LABEL.matcher(norm(f.label)).find() || "tel".equals(f.type);
        return phoneField && value.trim().startsWith("+") ? frenchPhone(value) : value;
    }

    private static final Pattern PHONE_LABEL = Pattern.compile("telephone|phone|portable|mobile|numero de tel");

    /** "+33 7 59 36 26 68" / "+33759362668" -> "0759362668"; other numbers: digits only. */
    static String frenchPhone(String phone) {
        if (phone == null) {
            return "";
        }
        String digits = phone.replaceAll("[^0-9+]", "");
        if (digits.startsWith("+33")) {
            return "0" + digits.substring(3);
        }
        if (digits.startsWith("0033")) {
            return "0" + digits.substring(4);
        }
        return digits.replace("+", "");
    }

    static String norm(String s) {
        if (s == null) {
            return "";
        }
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replace('’', '\'');
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String host(String url) {
        try {
            return java.net.URI.create(url).getHost();
        } catch (RuntimeException e) {
            return url;
        }
    }

    static final class Field {
        Frame frame;
        String id;
        String type;
        String label;
        String name;
        boolean required;
        boolean filled;
        final List<String> options = new ArrayList<>();
    }
}
