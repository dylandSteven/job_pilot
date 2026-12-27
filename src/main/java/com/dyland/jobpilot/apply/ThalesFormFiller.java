package com.dyland.jobpilot.apply;

import com.microsoft.playwright.FileChooser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import com.dyland.jobpilot.offer.ApplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fills a Thales application (careers.thalesgroup.com) step by step, from the codegen recording.
 *
 * <p>What it does: opens the offer, clicks "Apply Now", fills what it knows (name, email, state, phone type,
 * source, CV, school, diploma, start date) and clicks Next.
 *
 * <p>Consent boxes: ticked only if you set jobpilot.apply.auto-consent=true (your standing consent).
 * <p>Gender: voluntary; answered only if you set jobpilot.apply.gender, otherwise left to you.
 * <p>What it NEVER does (guardrails): answer the
 * offer-specific multiple-choice questions, or click Submit. On those pages it waits for you
 * (up to {@link #HUMAN_WAIT_MINUTES} minutes), then continues. It stops on the review page with Submit.
 *
 * <p>The form changes between offers and over time: every field is optional here. A field that isn't on the
 * page is skipped, never an error. Check the log to see what was filled.
 */
@Component
public class ThalesFormFiller {

    private static final Logger log = LoggerFactory.getLogger(ThalesFormFiller.class);

    private static final int MAX_STEPS = 10;
    private static final int HUMAN_WAIT_MINUTES = 10;
    /** After the review page: how long to wait for you to click Submit before giving up on auto-marking. */
    private static final int SUBMIT_WAIT_MINUTES = 30;
    private static final Pattern THALES_REF = Pattern.compile("\\b(R\\d{6,8})\\b");

    private final BrowserSession browser;
    private final ApplicantInfo me;
    private final ApplicationService applications;

    private final org.springframework.beans.factory.ObjectProvider<AiFormFiller> ai;

    public ThalesFormFiller(BrowserSession browser, ApplicantInfo me, ApplicationService applications,
                            org.springframework.beans.factory.ObjectProvider<AiFormFiller> ai) {
        this.browser = browser;
        this.me = me;
        this.applications = applications;
        this.ai = ai;
    }

    /** Starts filling in the background; follow progress in the app log and in the browser window. */
    public void start(String offerUrl, String source) {
        start(offerUrl, source, null);
    }

    /**
     * offerId (optional) = the stored offer: marked APPLIED when you submit (thank-you page)
     * or when Thales says you already applied. Without it, nothing is marked.
     */
    public void start(String offerUrl, String source, Long offerId) {
        if (!offerUrl.contains("thalesgroup.com")) {
            throw new IllegalArgumentException("Not a Thales offer URL: " + offerUrl);
        }
        if (!Files.isReadable(me.cvFile())) {
            throw new IllegalArgumentException("CV not found: " + me.cvFile() + " (set jobpilot.apply.cv-file)");
        }
        browser.runInBackground(() -> fill(offerUrl, source, offerId));
    }

    private void fill(String offerUrl, String source, Long offerId) {
        log.info("Thales: start (auto-consent {}, AI tool {}, CV {}, email {})", me.autoConsent() ? "ON" : "OFF", me.aiToolConsent(),
                me.cvFile().getFileName(), me.email().isBlank() ? "NOT SET" : "set");
        Page page = browser.context().newPage();
        page.onDialog(dialog -> dialog.dismiss());   // the recording showed "leave page?" dialogs on Next
        String english = englishVersion(offerUrl);
        page.navigate(english);
        page.bringToFront();
        // 27/12/2026: offers posted only on the French site (…EXTERNALFRFR, e.g. R0345719) don't exist on
        // /global/en/: "the job you are trying to apply for is no longer available". Then use the French page.
        if (!english.equals(offerUrl)) {
            page.waitForTimeout(2500);
            if (ExpiredOffer.says(page)) {
                log.info("Thales: this offer is only on the French site: using it (French labels, check every step).");
                page.navigate(offerUrl);
                page.waitForTimeout(2500);
            }
        }
        if (ExpiredOffer.says(page)) {
            log.info("Thales: the offer is no longer available on the French site either.");
            Notifier.needsYou("This Thales offer is no longer available.");
            return;
        }
        closeChatbot(page);

        clickApplyNow(page);

        boolean cvUploaded = false;
        for (int step = 1; step <= MAX_STEPS; step++) {
            page.waitForTimeout(2000);   // the form is a single-page app: let the step render
            if (alreadyApplied(page)) {
                log.info("Thales: you already applied to this offer. Nothing to do.");
                markApplied(offerId, offerUrl, "Thales: already applied (seen by filler)");
                return;
            }
            if (isReviewPage(page)) {
                log.info("Thales: review page reached. Check everything and click Submit yourself.");
                waitForSubmit(page, offerId, offerUrl);
                return;
            }
            waitForOverlay(page);
            // CV first: Thales reads the CV and overwrites the fields with what it finds, then we correct them.
            if (!cvUploaded && uploadCvIfAsked(page)) {
                cvUploaded = true;
                page.waitForTimeout(3000);
                waitForOverlay(page);
            }
            fillKnownFields(page, source);
            // 27/12/2026: French-only offers have a French form; the labels above are English. The AI filler
            // reads this step's fields and fills what's still empty (from profile.yaml only).
            if (page.url().contains("/fr/fr/")) {
                fillStepWithAi(page, offerId);
            }
            if (me.autoConsent()) {
                tickConsents(page);
            }
            if (!waitForHuman(page)) {
                log.warn("Thales: stopped, nothing done for {} minutes.", HUMAN_WAIT_MINUTES);
                return;
            }
            Locator next = page.getByRole(AriaRole.BUTTON,
                    new Page.GetByRoleOptions().setName(Pattern.compile("^\\s*(Next|Suivant)\\s*$")));
            if (next.count() == 0) {
                log.info("Thales: no Next button on this step, stopping here.");
                return;
            }
            String before = page.url();
            next.first().click();
            page.waitForTimeout(2500);
            if (page.url().equals(before) && !isReviewPage(page)) {
                // Next didn't move: the site rejected something (an error message is on the page).
                log.info("Thales: 'Next' didn't move to the next step, the site wants a correction. "
                        + "Fix the field in red and click Next yourself; I continue after that.");
                page.bringToFront();
                if (!waitForUrlChange(page, before)) {
                    log.warn("Thales: stopped, still on the same step after {} minutes.", HUMAN_WAIT_MINUTES);
                    return;
                }
            }
            log.info("Thales: step {} done", step);
        }
    }

    // ---- what JobPilot fills ----

    private void fillKnownFields(Page page, String source) {
        selectIfPresent(page, "How did you hear about us?*", "Job Board");
        waitForOptions(page, "Source*");   // its options load only after "How did you hear" is answered
        selectContainingIfPresent(page, "Source*", source);
        fillTextboxIfEmpty(page, "Given Name", me.givenName());
        fillTextboxIfEmpty(page, "Family Name", me.familyName());
        fillTextboxIfEmpty(page, "Email address", me.email());
        selectIfPresent(page, "state*", "FRA-31");                 // Haute-Garonne
        selectByLabelIfPresent(page, "City", "Toulouse");
        selectIfPresent(page, "Phone Device Type*", "Mobile");
        fillTextboxIfEmpty(page, "Phone Number", me.phone());
        fillTextboxIfEmpty(page, "Postal Code", me.postalCode());
        fillTextboxIfEmpty(page, "Dans quelle école êtes-vous ?", me.school());
        fillTextboxIfEmpty(page, "Indiquez le titre du diplôme", me.diploma());
        fillTextboxIfEmpty(page, "A quelle date doit débuter", me.internshipStart());
        selectByLabelIfPresent(page, "Please specify your Gender*", me.gender());   // only if you set it
    }

    /**
     * The page has several "Apply Now" elements (header, sticky bar, mobile menu); only some are visible,
     * and the Career Bot pops up over them a few seconds after loading. So: close the bot, click the first
     * VISIBLE one. If that fails, you click it yourself; either way we wait until the form shows up.
     */
    private void clickApplyNow(Page page) {
        page.waitForTimeout(3000);   // let the Career Bot appear, then close it
        closeChatbot(page);
        Locator apply = page.getByText(Pattern.compile("^\\s*(Apply Now|Postulez maintenant)"))
                .locator("visible=true").first();
        boolean clicked = false;
        try {
            apply.click(new Locator.ClickOptions().setTimeout(8_000));
            clicked = true;
        } catch (RuntimeException e) {
            // 27/12/2026: the French Career Bot ("Robot Thales") covered the button. Close it again, then go to
            // the link's address, or click through whatever covers it.
            closeChatbot(page);
            try {
                Locator link = apply.locator("xpath=ancestor-or-self::a[1]");
                String href = link.count() > 0 ? link.first().getAttribute("href") : null;
                if (href != null && !href.isBlank() && !href.startsWith("#") && !href.startsWith("javascript")) {
                    page.navigate(href.startsWith("http") ? href : java.net.URI.create(page.url()).resolve(href).toString());
                } else {
                    apply.click(new Locator.ClickOptions().setTimeout(5_000).setForce(true));
                }
                clicked = true;
            } catch (RuntimeException again) {
                log.info("Thales: couldn't click 'Apply Now' myself. Click it in the browser, I'll take over from the form.");
                Notifier.needsYou("Click 'Postulez maintenant' on the Thales page.");
                page.bringToFront();
            }
        }
        if (clicked) {
            log.info("Thales: clicked 'Apply Now'.");
        }
        // The form is there when its first question is (English or French form).
        Locator formStarted = page.getByLabel(Pattern.compile("How did you hear about us|Comment avez-vous", Pattern.CASE_INSENSITIVE))
                .or(page.getByRole(AriaRole.TEXTBOX, new Page.GetByRoleOptions().setName(Pattern.compile("Given Name|Prénom"))))
                .or(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions()
                        .setName(Pattern.compile("Upload Resume|Télécharger|Importer|Charger", Pattern.CASE_INSENSITIVE))));
        try {
            formStarted.first().waitFor(new Locator.WaitForOptions().setTimeout(HUMAN_WAIT_MINUTES * 60_000.0));
        } catch (RuntimeException e) {
            log.info("Thales: the form didn't show up; I continue with what's on the page.");
        }
    }

    /** French steps: the AI filler fills the fields this step still has empty. */
    private void fillStepWithAi(Page page, Long offerId) {
        AiFormFiller filler = ai.getIfAvailable();
        if (filler == null) {
            return;
        }
        String title = null;
        String company = "Thales";
        boolean internship = false;
        if (offerId != null) {
            var offer = applications.find(offerId);
            title = offer.getTitle();
            internship = title != null && title.toLowerCase().matches(".*\\b(stage|stagiaire|intern|internship)\\b.*");
        }
        filler.fillStep(page, title, company, internship);
    }

    /** Uploads the CV once per application. Returns true when it was uploaded on this step. */
    private boolean uploadCvIfAsked(Page page) {
        Locator input = page.locator("input[type=file]");
        if (input.count() == 0) {
            Locator button = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Upload Resume"));
            if (button.count() == 0 || !button.first().isVisible()) {
                return false;
            }
            // Clicking opens the OS file dialog; Playwright catches it and gives the file instead.
            FileChooser chooser = page.waitForFileChooser(() -> button.first().click());
            chooser.setFiles(me.cvFile());
        } else {
            input.first().setInputFiles(me.cvFile());   // works even if the input is hidden: no click needed
        }
        log.info("Thales: CV uploaded ({})", me.cvFile().getFileName());
        return true;
    }

    /** The site shows a loading overlay between steps; clicking while it's there fails. */
    private static void waitForOverlay(Page page) {
        Locator overlay = page.locator(".overlaybg");
        if (overlay.count() > 0) {
            try {
                overlay.first().waitFor(new Locator.WaitForOptions()
                        .setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN).setTimeout(15_000));
            } catch (RuntimeException e) {
                log.info("Thales: loading overlay still visible, continuing anyway");
            }
        }
    }

    /**
     * The filler knows the English labels ("Given Name", "state*"...). The French site (/fr/fr/job/...)
     * shows the same form in French, so always open the English version of the offer.
     */
    static String englishVersion(String url) {
        // …EXTERNALFRFR = posted on the French site only: /global/en/ says "no longer available" (27/12/2026).
        if (url.contains("EXTERNALFRFR")) {
            return url;
        }
        return url.replaceFirst("careers\\.thalesgroup\\.com/[a-z]{2}/[a-z]{2}/", "careers.thalesgroup.com/global/en/");
    }

    /** Waits for the thank-you page after YOUR click on Submit, then marks the offer APPLIED. */
    private void waitForSubmit(Page page, Long offerId, String offerUrl) {
        if (offerId == null) {
            log.info("Thales: no offerId given, so nothing will be marked. After submitting: "
                    + "POST /api/offers/<id>/applied?ref=...");
            return;
        }
        long deadline = System.currentTimeMillis() + SUBMIT_WAIT_MINUTES * 60_000L;
        while (System.currentTimeMillis() < deadline) {
            if (page.isClosed()) {
                log.info("Thales: page closed before the thank-you page; offer {} not marked.", offerId);
                return;
            }
            String url = page.url();
            if (url.contains("applythankyou") || url.contains("status=success")) {
                markApplied(offerId, offerUrl, "Thales: submitted (thank-you page)");
                return;
            }
            if (alreadyApplied(page)) {
                markApplied(offerId, offerUrl, "Thales: already applied");
                return;
            }
            page.waitForTimeout(2000);
        }
        log.info("Thales: no thank-you page after {} minutes; offer {} not marked. If you submitted: "
                + "POST /api/offers/{}/applied", SUBMIT_WAIT_MINUTES, offerId, offerId);
    }

    private void markApplied(Long offerId, String offerUrl, String note) {
        if (offerId == null) {
            return;
        }
        Matcher m = THALES_REF.matcher(offerUrl);
        try {
            applications.markApplied(offerId, m.find() ? m.group(1) : null, note);
        } catch (RuntimeException e) {
            log.warn("Thales: could not mark offer {} applied: {}", offerId, e.getMessage());
        }
    }

    private static boolean alreadyApplied(Page page) {
        return page.url().contains("status=alreadyApplied");
    }

    /**
     * Ticks the consent boxes. Only when jobpilot.apply.auto-consent=true: by setting it, YOU give these answers
     * for every Thales application.
     *
     * <p>The privacy box is a real choice between two options: the recruiter may or may not be assisted by an
     * AI tool ("your choice will not affect your application"). jobpilot.apply.ai-tool-consent picks one:
     * agree (what you chose in both recordings) or disagree.
     *
     * <p>The labels start with a red "*" and the real inputs are hidden behind custom boxes, so: match on
     * a part of the text (not the start), and if check() fails, click the label text instead.
     */
    private void tickConsents(Page page) {
        String privacy = me.aiToolConsent().equalsIgnoreCase("disagree")
                ? "Privacy Notice and I do not agree"
                : "Privacy Notice and I agree";
        for (String text : new String[]{privacy, "I want to be considered for other Job Opportunities",
                "I consent to receive update messages"}) {
            tick(page, text);
        }
    }

    /**
     * Ticks one consent box the way a person does: a real click on its label.
     *
     * <p>Why not check(): the form keeps its own state (a JSON-schema form). check() on the hidden input
     * draws the tick but the form doesn't register it, so Next answers "is a required property" and the
     * box is cleared again. A click on the label goes through the form's own handlers.
     *
     * <p>A plain String name in Playwright = case-insensitive "contains" match (not Pattern.quote:
     * its \\Q...\\E is not understood by JavaScript regexes).
     */
    private static void tick(Page page, String text) {
        Locator box = page.getByRole(AriaRole.CHECKBOX, new Page.GetByRoleOptions().setName(text));
        if (box.count() == 0) {
            log.info("Thales: consent box '{}' not found on this step", text);
            return;
        }
        for (int attempt = 1; attempt <= 3 && !box.first().isChecked(); attempt++) {
            page.getByText(text).first().click();
            page.waitForTimeout(700);   // let the form update its state
        }
        if (box.first().isChecked()) {
            log.info("Thales: ticked '{}' (auto-consent)", text);
        } else {
            log.info("Thales: couldn't tick '{}', please tick it yourself", text);
        }
    }

    // ---- what YOU do: the tool waits ----

    /** True when nothing on the page is waiting for you (or you did it). False after the timeout. */
    private boolean waitForHuman(Page page) {
        long deadline = System.currentTimeMillis() + HUMAN_WAIT_MINUTES * 60_000L;
        boolean announced = false;
        while (needsHuman(page)) {
            if (!announced) {
                log.info("Thales: your turn on this step (consent boxes / gender / offer questions). "
                        + "Fill them in the browser; I continue by myself.");
                page.bringToFront();
                announced = true;
            }
            if (System.currentTimeMillis() > deadline) {
                return false;
            }
            page.waitForTimeout(1500);
        }
        return true;
    }

    /** Each step has its own URL (...&step=2&stepname=...): wait until it changes. */
    private static boolean waitForUrlChange(Page page, String before) {
        long deadline = System.currentTimeMillis() + HUMAN_WAIT_MINUTES * 60_000L;
        while (page.url().equals(before)) {
            if (System.currentTimeMillis() > deadline) {
                return false;
            }
            page.waitForTimeout(1500);
        }
        return true;
    }

    private boolean needsHuman(Page page) {
        Locator privacy = page.getByRole(AriaRole.CHECKBOX,
                new Page.GetByRoleOptions().setName(Pattern.compile("I have read the Privacy Notice")));
        if (privacy.count() > 0) {
            boolean oneChecked = false;
            for (int i = 0; i < privacy.count(); i++) {
                oneChecked |= privacy.nth(i).isChecked();
            }
            if (!oneChecked) {
                return true;
            }
        }
        Locator gender = page.getByLabel("Please specify your Gender*");
        if (gender.count() > 0 && gender.first().inputValue().isBlank()) {
            return true;
        }
        // Offer-specific questions (stage duration, education level, regions...): any empty required select.
        // and any empty required text field (postal code, phone...) the tool couldn't fill.
        return (boolean) page.evaluate("() => [...document.querySelectorAll("
                + "'select[required], select[aria-required=\"true\"], input[required]:not([type=checkbox]):not([type=file]), "
                + "input[aria-required=\"true\"]:not([type=checkbox]):not([type=file])')]"
                + ".some(e => e.offsetParent !== null && !e.value)");
    }

    private static boolean isReviewPage(Page page) {
        return page.getByRole(AriaRole.BUTTON,
                new Page.GetByRoleOptions().setName(Pattern.compile("^\\s*(Submit|Soumettre|Envoyer ma candidature)\\s*$"))).count() > 0;
    }

    // ---- small helpers: every field is optional ----

    private static void fillTextboxIfEmpty(Page page, String name, String value) {
        if (value == null || value.isBlank()) return;
        Locator box = page.getByRole(AriaRole.TEXTBOX, new Page.GetByRoleOptions().setName(name));
        if (box.count() > 0 && box.first().isVisible() && box.first().inputValue().isBlank()) {
            box.first().fill(value);
            log.info("Thales: filled '{}'", name);
        }
    }

    /** Select by option value or visible text (Playwright tries both). */
    private static void selectIfPresent(Page page, String label, String option) {
        if (option == null || option.isBlank()) return;
        Locator select = page.getByLabel(label);
        if (select.count() > 0 && select.first().isVisible() && select.first().inputValue().isBlank()) {
            try {
                select.first().selectOption(option);
                log.info("Thales: selected '{}' = {}", label, option);
            } catch (RuntimeException e) {
                log.info("Thales: option '{}' not available for '{}', left for you", option, label);
            }
        }
    }

    /** Picks the first option whose value or text contains the word, ignoring case ("linkedin" → "LinkedIn"). */
    private static void selectContainingIfPresent(Page page, String label, String word) {
        if (word == null || word.isBlank()) return;
        Locator select = page.getByLabel(label);
        if (select.count() == 0 || !select.first().isVisible() || !select.first().inputValue().isBlank()) return;
        String value = (String) select.first().evaluate(
                "(s, w) => { const o = [...s.options].find(o => (o.value + ' ' + o.text).toLowerCase().includes(w.toLowerCase()));"
                        + " return o ? o.value : null; }", word);
        if (value == null) {
            // Show what the site offers, so the right word can be configured; then try a neutral answer.
            Object options = select.first().evaluate("s => [...s.options].map(o => o.value + ' = ' + o.text.trim())");
            log.info("Thales: no '{}' option containing '{}'. Options are: {}", label, word, options);
            for (String fallback : new String[]{"other", "autre"}) {
                value = (String) select.first().evaluate(
                        "(s, w) => { const o = [...s.options].find(o => (o.value + ' ' + o.text).toLowerCase().includes(w));"
                                + " return o ? o.value : null; }", fallback);
                if (value != null) break;
            }
        }
        if (value != null) {
            select.first().selectOption(value);
            log.info("Thales: selected '{}' = {}", label, value);
        } else {
            log.info("Thales: '{}' left for you", label);
        }
    }

    /** Waits up to 5 s until a dependent dropdown has real options (not only "Please Select"). */
    private static void waitForOptions(Page page, String label) {
        Locator select = page.getByLabel(label);
        for (int i = 0; i < 10 && select.count() > 0; i++) {
            // "Please Select" placeholders have an empty value: wait for a real option.
            Number n = (Number) select.first().evaluate("s => [...s.options].filter(o => o.value).length");
            if (n.intValue() > 0) return;
            page.waitForTimeout(500);
        }
    }

    private static void selectByLabelIfPresent(Page page, String label, String visibleText) {
        if (visibleText == null || visibleText.isBlank()) return;
        Locator select = page.getByLabel(label, new Page.GetByLabelOptions().setExact(true));
        if (select.count() > 0 && select.first().isVisible() && select.first().inputValue().isBlank()) {
            try {
                select.first().selectOption(new com.microsoft.playwright.options.SelectOption().setLabel(visibleText));
                log.info("Thales: selected '{}' = {}", label, visibleText);
            } catch (RuntimeException e) {
                log.info("Thales: '{}' not in '{}', left for you", visibleText, label);
            }
        }
    }

    private static void closeChatbot(Page page) {
        // English "Close Chatbot Window"; the French bot has a French name (27/12/2026).
        Locator close = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions()
                .setName(Pattern.compile("(Close|Fermer).*(Chatbot|chat|fen[êe]tre|window)", Pattern.CASE_INSENSITIVE)));
        try {
            if (close.count() > 0 && close.first().isVisible()) {
                close.first().click(new Locator.ClickOptions().setTimeout(3000));
            }
        } catch (RuntimeException e) {
            // not closable now: the apply click handles a covered button
        }
    }

    /** What the filler types. Values from application.yml (jobpilot.apply.*), personal data stays local. */
    @Component
    public static class ApplicantInfo {
        private final String givenName, familyName, email, phone, postalCode, school, diploma, internshipStart;
        private final Path cvFile;
        private final boolean autoConsent;
        private final String aiToolConsent;
        private final String gender;
        private final String portfolio;   // 27/12/2026: for "Site web / Portfolio" fields

        public ApplicantInfo(
                @Value("${jobpilot.apply.given-name:Dyland}") String givenName,
                @Value("${jobpilot.apply.family-name:Saldana}") String familyName,
                @Value("${jobpilot.apply.email:}") String email,
                @Value("${jobpilot.apply.phone:}") String phone,
                @Value("${jobpilot.apply.postal-code:}") String postalCode,
                @Value("${jobpilot.apply.school:Université Toulouse Capitole}") String school,
                @Value("${jobpilot.apply.diploma:Master 1 Innovative Information Systems (2IS)}") String diploma,
                @Value("${jobpilot.apply.internship-start:2027-01-15}") String internshipStart,
                @Value("${jobpilot.apply.cv-file:${user.home}/.jobpilot/CV_FR_Dyland_Saldana.pdf}") String cvFile,
                @Value("${jobpilot.apply.auto-consent:false}") boolean autoConsent,
                @Value("${jobpilot.apply.ai-tool-consent:agree}") String aiToolConsent,
                @Value("${jobpilot.apply.gender:}") String gender,
                @Value("${jobpilot.apply.portfolio:}") String portfolio) {
            this.portfolio = portfolio;
            this.givenName = givenName;
            this.familyName = familyName;
            this.email = email;
            this.phone = phone;
            this.postalCode = postalCode;
            this.school = school;
            this.diploma = diploma;
            this.internshipStart = internshipStart;
            this.cvFile = Path.of(cvFile);
            this.autoConsent = autoConsent;
            this.aiToolConsent = aiToolConsent;
            this.gender = gender;
        }

        String givenName() { return givenName; }
        String familyName() { return familyName; }
        String email() { return email; }
        String phone() { return phone; }
        String postalCode() { return postalCode; }
        String school() { return school; }
        String diploma() { return diploma; }
        String internshipStart() { return internshipStart; }
        Path cvFile() { return cvFile; }
        boolean autoConsent() { return autoConsent; }
        String aiToolConsent() { return aiToolConsent; }
        /** Voluntary, empty by default (the tool then waits for you). Exact option text, e.g. "Male", "Prefer not to say". */
        String gender() { return gender; }
        String portfolio() { return portfolio; }
    }
}
