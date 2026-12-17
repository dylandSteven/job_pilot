package com.dyland.jobpilot.apply;

import com.dyland.jobpilot.apply.ThalesFormFiller.ApplicantInfo;
import com.dyland.jobpilot.letter.Letter;
import com.dyland.jobpilot.letter.LetterPdf;
import com.dyland.jobpilot.letter.LetterRepository;
import com.dyland.jobpilot.letter.LetterStatus;
import com.dyland.jobpilot.offer.ApplicationService;
import com.microsoft.playwright.FileChooser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fills an SAP SuccessFactors application: Atos (jobs.atos.net, career5.successfactors.eu, recording of 14/12/2026)
 * and Capgemini (career5.successfactors.eu?company=capgemitecP3, seen 17/12/2026). Each company is a separate
 * SuccessFactors site: your Atos account is NOT your Capgemini account (create one per company, yourself).
 *
 * <p>What it does: opens the offer, clicks "Postuler »", waits while YOU log in (the login has a reCAPTCHA:
 * never automated, no password anywhere in JobPilot), then:
 * CV (only if none is attached), cover letter (removes the one left from the previous application, uploads
 * the approved letter as a PDF), "Comment avez-vous entendu parler de ce poste ?", Currency = EUR.
 *
 * <p>What it NEVER does: fill the salary (changes per offer), or click "Postuler" at the end. It then waits for
 * "Votre candidature a été envoyée" after YOUR click and marks the offer APPLIED and the letter SENT.
 */
@Component
public class SuccessFactorsFormFiller {

    private static final Logger log = LoggerFactory.getLogger(SuccessFactorsFormFiller.class);

    private static final int LOGIN_WAIT_MINUTES = 10;
    private static final int SUBMIT_WAIT_MINUTES = 30;
    private static final Pattern ATOS_JOB_ID = Pattern.compile("/(\\d{6,})/?");
    private static final Pattern FROM_DEVICE = Pattern.compile("Charger depuis l.appareil");
    private static final String SUCCESS_TEXT = "Votre candidature a été envoyée";

    private final BrowserSession browser;
    private final ApplicantInfo me;
    private final ApplicationService applications;
    private final LetterRepository letters;
    private final Path letterDir;
    private final String internshipSalary;
    private final CandidateAnswers answers;

    public SuccessFactorsFormFiller(BrowserSession browser, ApplicantInfo me, ApplicationService applications,
                          LetterRepository letters,
                          @Value("${jobpilot.apply.letter-dir:${user.home}/.jobpilot/letters}") String letterDir,
                          @Value("${jobpilot.apply.internship-salary:}") String internshipSalary,
                          CandidateAnswers answers) {
        this.browser = browser;
        this.me = me;
        this.applications = applications;
        this.letters = letters;
        this.letterDir = Path.of(letterDir);
        this.internshipSalary = internshipSalary.strip();
        this.answers = answers;
    }

    /**
     * @param source   where you found the offer: hellowork, indeed, jooble, linkedin, atos (decides the answer
     *                 to "Comment avez-vous entendu parler de ce poste ?")
     * @param offerId  optional: marked APPLIED after your submit
     * @param letterId optional: must be APPROVED; uploaded as PDF, marked SENT after your submit
     */
    public void start(String offerUrl, String source, Long offerId, Long letterId) {
        start(offerUrl, source, offerId, letterId, false);
    }

    /** internship = true: "Prétentions salariales" gets jobpilot.apply.internship-salary (if set). */
    public void start(String offerUrl, String source, Long offerId, Long letterId, boolean internship) {
        if (!offerUrl.startsWith("http")) {
            throw new IllegalArgumentException("Not a URL: " + offerUrl);
        }
        if (!Files.isReadable(me.cvFile())) {
            throw new IllegalArgumentException("CV not found: " + me.cvFile() + " (set jobpilot.apply.cv-file)");
        }
        Path letterPdf = null;
        if (letterId != null) {
            Letter letter = letters.findByIdWithOffer(letterId)
                    .orElseThrow(() -> new IllegalArgumentException("No letter " + letterId));
            if (letter.getStatus() == LetterStatus.SENT) {
                throw new IllegalArgumentException("Letter " + letterId + " is already SENT and can't be reused. "
                        + "Write a new one: POST /api/letters/generate/{offerId}, read it, approve it.");
            }
            if (letter.getStatus() != LetterStatus.APPROVED) {
                throw new IllegalArgumentException("Letter " + letterId + " is " + letter.getStatus()
                        + ": read it and approve it first (POST /api/letters/" + letterId + "/approve)");
            }
            try {
                letterPdf = LetterPdf.write(letter, letterDir);
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }
        Path pdf = letterPdf;
        browser.runInBackground(() -> fill(offerUrl, source, offerId, letterId, pdf, internship));
    }

    private void fill(String offerUrl, String source, Long offerId, Long letterId, Path letterPdf, boolean internship) {
        log.info("SF: start (source {}, letter {}, offer {})", source,
                letterPdf == null ? "NONE" : letterPdf.getFileName(), offerId == null ? "not tracked" : offerId);
        Page page = browser.context().newPage();
        page.navigate(offerUrl);
        page.bringToFront();
        if (!isSuccessFactors(page.url())) {
            // Stored offers come from alerts (Indeed, Hellowork...): you click their "Postuler" button,
            // and the filler continues on the jobs.atos.net page it opens (same tab or new tab).
            log.info("SF: this is the {} page. I continue once the company's SuccessFactors page opens.", host(page.url()));
            clickApplyNow(page);
            page = waitForAtosPage(page);
            if (page == null) {
                log.warn("SF: no SuccessFactors page after {} minutes, stopping.", LOGIN_WAIT_MINUTES);
                return;
            }
            page.bringToFront();
            page.waitForLoadState();
        }
        String atosUrl = page.url();

        if (alreadyApplied(page)) {
            log.info("SF: you already applied to this offer.");
            done(offerId, letterId, atosUrl, "SF: already applied");
            return;
        }
        Locator postuler = page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Postuler »"));
        if (postuler.count() > 0) {
            postuler.first().click();
        } else {
            log.info("SF: no 'Postuler »' link (already on the form?).");
        }

        if (!waitForForm(page)) {
            log.warn("SF: application form not reached after {} minutes, stopping.", LOGIN_WAIT_MINUTES);
            return;
        }
        if (alreadyApplied(page)) {
            log.info("SF: you already applied to this offer.");
            done(offerId, letterId, atosUrl, "SF: already applied");
            return;
        }
        page.waitForTimeout(1500);

        Page form = page;
        boolean[] letterAttached = {false};
        step("CV", () -> uploadCvIfMissing(form));
        step("cover letter", () -> letterAttached[0] = replaceLetter(form, letterPdf));
        step("source", () -> answerSource(form, source));
        step("currency", () -> selectIfPresent(form, "Currency", "EUR"));
        step("salary", () -> fillSalary(form, internship));
        step("account e-mail", () -> fillAccountEmail(form));
        step("questions", () -> answerQuestions(form));

        if (letterPdf != null && !letterAttached[0]) {
            log.warn("SF: the cover letter is NOT attached. Attach {} yourself BEFORE clicking Postuler.", letterPdf);
        }
        log.info("SF: done. Now YOU: check every section and click 'Postuler'.");
        // The letter is marked SENT only if it was attached by the filler (otherwise you mark it yourself).
        waitForSubmit(page, offerId, letterAttached[0] ? letterId : null, atosUrl);
    }

    /** One failing step (site changed, slow page) must not stop the others: log it and go on. */
    private static void step(String name, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage().lines().findFirst().orElse("");
            log.warn("SF: step '{}' failed ({}), do it yourself.", name, msg);
        }
    }

    /**
     * Company job pages (careers.capgemini.com...): "Postuler" opens a menu with "Postuler maintenant" and
     * "Commencer à postuler avec LinkedIn". Only "Postuler maintenant" is clicked (no LinkedIn automation).
     * Other pages (Indeed, Hellowork): nothing found here, you click their button yourself.
     */
    private static void clickApplyNow(Page page) {
        try {
            Locator now = page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Postuler maintenant"))
                    .or(page.getByText("Postuler maintenant", new Page.GetByTextOptions().setExact(true)))
                    .locator("visible=true");
            if (now.count() == 0 || !now.first().isVisible()) {
                Locator menu = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Postuler"))
                        .or(page.getByText("Postuler", new Page.GetByTextOptions().setExact(true)))
                        .locator("visible=true");
                if (menu.count() == 0) {
                    log.info("SF: click the site's apply button yourself.");
                    return;
                }
                menu.first().click(new Locator.ClickOptions().setTimeout(5000));
                page.waitForTimeout(800);
            }
            now.first().click(new Locator.ClickOptions().setTimeout(5000));
            log.info("SF: clicked 'Postuler maintenant'.");
        } catch (RuntimeException e) {
            log.info("SF: couldn't open the apply menu, click 'Postuler' > 'Postuler maintenant' yourself.");
        }
    }

    static boolean isSuccessFactors(String url) {
        return url.contains("successfactors.") || url.contains("jobs.atos.net");
    }

    /** Waits for a SuccessFactors page in any tab of the browser. */
    private Page waitForAtosPage(Page start) {
        long deadline = System.currentTimeMillis() + LOGIN_WAIT_MINUTES * 60_000L;
        while (System.currentTimeMillis() < deadline) {
            for (Page p : browser.context().pages()) {
                if (!p.isClosed() && isSuccessFactors(p.url())) {
                    return p;
                }
            }
            Page ticker = start.isClosed() ? browser.context().pages().stream().filter(p -> !p.isClosed())
                    .findFirst().orElse(null) : start;
            if (ticker == null) {
                return null;
            }
            ticker.waitForTimeout(1000);   // lets Playwright process new-tab events
        }
        return null;
    }

    private static String host(String url) {
        try {
            return java.net.URI.create(url).getHost();
        } catch (RuntimeException e) {
            return url;
        }
    }

    /** The application page shows the CV slot; the login page doesn't. Waits while you log in. */
    private boolean waitForForm(Page page) {
        Locator form = page.locator("div.attachmentLabel")
                .or(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(Pattern.compile("^CV"))));
        if (form.count() > 0) {
            return true;
        }
        log.info("SF: log in yourself (e-mail, password, reCAPTCHA) or create this company's account. I wait up to {} minutes.",
                LOGIN_WAIT_MINUTES);
        page.bringToFront();
        try {
            form.first().waitFor(new Locator.WaitForOptions().setTimeout(LOGIN_WAIT_MINUTES * 60_000.0));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Your Atos profile keeps the last CV: upload only if the slot is empty. */
    private void uploadCvIfMissing(Page page) {
        Locator existing = page.getByRole(AriaRole.BUTTON,
                new Page.GetByRoleOptions().setName(Pattern.compile("^CV Modifier le document")));
        if (existing.count() > 0) {
            log.info("SF: a CV is already attached, kept (replace it yourself if needed).");
            return;
        }
        Locator slot = page.locator("div.attachmentLabel").filter(new Locator.FilterOptions().setHasText("Charger un CV"))
                .or(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(Pattern.compile("^CV"))));
        if (slot.count() == 0) {
            log.info("SF: CV slot not found, attach your CV yourself.");
            return;
        }
        boolean ok = uploadToSlot(page, slot.first(), me.cvFile());
        log.info("SF: CV {} ({})", ok ? "uploaded" : "upload NOT confirmed, attach it yourself", me.cvFile().getFileName());
    }

    /**
     * The profile also keeps the previous application's letter: never send it to another company.
     * Removes it, then uploads this offer's letter (if one was given).
     */
    private boolean replaceLetter(Page page, Path letterPdf) {
        Locator old = page.getByRole(AriaRole.BUTTON,
                new Page.GetByRoleOptions().setName(Pattern.compile("^Lettre de motivation Supprimer le document")));
        if (old.count() > 0) {
            old.first().click();
            Locator ok = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("OK").setExact(true));
            if (ok.count() > 0) {
                ok.first().click();
            }
            page.waitForTimeout(1500);
            log.info("SF: removed the letter left from the previous application.");
        }
        if (letterPdf == null) {
            log.info("SF: no letterId given, no cover letter attached (attach one yourself if you want).");
            return false;
        }
        // The visible slot is a div.attachmentLabel; the same text also exists in a hidden aria span
        // (getByText found that one and the div intercepted the click: run of 14/12/2026).
        Locator slot = page.locator("div.attachmentLabel").filter(
                new Locator.FilterOptions().setHasText("Joindre une lettre de motivation"));
        if (slot.count() == 0) {
            log.info("SF: cover letter slot not found, attach {} yourself.", letterPdf);
            return false;
        }
        boolean shown = uploadToSlot(page, slot.first(), letterPdf);
        log.info("SF: cover letter {} ({})", shown ? "uploaded" : "upload NOT confirmed", letterPdf.getFileName());
        return shown;
    }

    /**
     * Puts a file in a document slot. The slot behaves differently per site and state (runs of 14 and 17/12/2026):
     * logged-in Atos opens a menu ("Charger depuis l’appareil", Dropbox, Google); Capgemini without an account
     * opens the file dialog directly, or only through the "+" button under the slot. So: a file-dialog listener is
     * set BEFORE any click (whichever click opens the dialog, it gets the file), then slot, "+", menu are tried in
     * turn, and a hidden input[type=file] as last resort. Success = the file name shows on the page.
     */
    private boolean uploadToSlot(Page page, Locator slot, Path file) {
        String name = file.getFileName().toString();
        boolean[] chosen = {false};
        java.util.function.Consumer<FileChooser> handler = fc -> {
            if (!chosen[0]) {
                fc.setFiles(file);
                chosen[0] = true;
            }
        };
        page.onFileChooser(handler);
        try {
            slot.scrollIntoViewIfNeeded();
            List<Runnable> attempts = List.of(
                    () -> slot.click(new Locator.ClickOptions().setTimeout(5000)),
                    () -> clickFromDeviceMenu(page),
                    () -> slot.locator("xpath=..").locator("button, a, [role=button], .attachmentButton").last()
                            .click(new Locator.ClickOptions().setTimeout(3000)),   // the "+" under the slot
                    () -> clickFromDeviceMenu(page),
                    () -> slot.press("Enter"),
                    () -> clickFromDeviceMenu(page));
            for (Runnable attempt : attempts) {
                if (chosen[0]) {
                    break;
                }
                try {
                    attempt.run();
                } catch (RuntimeException ignored) {
                    // this way didn't work on this site: try the next one
                }
                page.waitForTimeout(1200);   // lets the file-dialog event arrive
            }
            if (!chosen[0]) {
                Locator input = page.locator("input[type=file]");
                if (input.count() > 0) {
                    input.last().setInputFiles(file);
                    chosen[0] = true;
                }
            }
        } finally {
            page.offFileChooser(handler);
        }
        if (!chosen[0]) {
            log.warn("SF: no file dialog opened for {}: attach it yourself.", name);
            return false;
        }
        page.waitForTimeout(3000);   // upload + refresh of the slot
        return page.getByText(name).count() > 0;
    }

    private static void clickFromDeviceMenu(Page page) {
        Locator fromDevice = page.getByText(FROM_DEVICE).locator("visible=true");
        if (fromDevice.count() > 0) {
            fromDevice.first().click(new Locator.ClickOptions().setTimeout(3000));
        }
    }

    /** "Comment avez-vous entendu parler de ce poste ?" (required) + the "préciser" box. */
    private void answerSource(Page page, String source) {
        Locator section = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Informations propres au poste"));
        Locator combo = page.getByRole(AriaRole.COMBOBOX, new Page.GetByRoleOptions().setName("Comment avez-vous entendu"));
        if (combo.count() == 0 || !combo.first().isVisible()) {
            if (section.count() > 0) {
                section.first().click();   // collapsed section
                page.waitForTimeout(1000);
            }
        }
        if (combo.count() == 0) {
            log.info("SF: 'Comment avez-vous entendu' not found, answer it yourself.");
            return;
        }
        String option = sourceOption(source);
        try {
            combo.first().click();
            page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName(option).setExact(true)).first()
                    .click(new Locator.ClickOptions().setTimeout(5000));
            log.info("SF: 'Comment avez-vous entendu' = {}", option);
        } catch (RuntimeException e) {
            log.warn("SF: could not select '{}' ({}), choose it yourself.", option, e.getMessage());
            return;
        }
        String detail = sourceDetail(source);
        Locator precise = page.getByRole(AriaRole.TEXTBOX, new Page.GetByRoleOptions().setName("Si vous avez selectionné"));
        if (detail != null && precise.count() > 0 && precise.first().inputValue().isBlank()) {
            precise.first().fill(detail);
        }
    }

    /** Options seen on 14/12/2026: Job Board, LinkedIN, Réponse annonce Job.atos.net, Events / Fairs... */
    static String sourceOption(String source) {
        String s = source == null ? "" : source.toLowerCase(Locale.ROOT);
        if (s.contains("linkedin")) {
            return "LinkedIN";
        }
        if (s.isBlank() || s.contains("atos")) {
            return "Réponse annonce Job.atos.net";
        }
        if (s.contains("forum") || s.contains("fair") || s.contains("salon")) {
            return "Events / Fairs";
        }
        return "Job Board";   // hellowork, indeed, jooble, welcome to the jungle...
    }

    /** Text for "Si vous avez sélectionné ..., veuillez préciser": the job board's name. */
    static String sourceDetail(String source) {
        if (!"Job Board".equals(sourceOption(source))) {
            return null;
        }
        String s = source.strip();
        return s.isEmpty() ? null : Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    /**
     * New account form (no account yet on THIS company's site). Capgemini, 17/12/2026, asks:
     * E-mail ×2, password ×2, Prénom, Nom, Code de région/pays, Numéro de téléphone, Pays de résidence,
     * "Etes-vous autorisé(e) à travailler…", "Avez-vous déjà été salarié(e) chez Capgemini ?", voluntary
     * disability/gender questions, WhatsApp, Pays/région de résidence, notifications, privacy statement.
     *
     * <p>Filled here: only plain facts from your config (e-mail, names, phone, country) and "never worked at
     * <company>" (from your work history). Left to YOU, always: passwords, work authorisation (your residence
     * situation, yours to state), disability/gender (voluntary, sensitive), WhatsApp, notifications, privacy statement.
     *
     * <p>Labels aren't linked to their inputs on this page (and a hidden login form has another "E-mail :"), so each
     * box is the first VISIBLE input after its label text.
     */
    private void fillAccountEmail(Page page) {
        if (page.getByText("Choisir un mot de passe").count() == 0) {
            return;   // logged in: no account form
        }
        // Dropdowns first: on 17/12/2026 the text boxes were empty again after the country code changed
        // (the form re-renders), so the text boxes are filled last.
        chooseAfterLabel(page, "Code de région/pays", "FR", "France");
        chooseAfterLabel(page, "Pays/région de résidence", "FR", "France");
        page.waitForTimeout(1500);
        fillAfterLabel(page, "E-mail :", me.email());
        fillAfterLabel(page, "Resaisissez l’adresse e-mail", me.email());
        fillAfterLabel(page, "Prénom :", me.givenName());
        fillAfterLabel(page, "Nom :", me.familyName());
        fillAfterLabel(page, "Numéro de téléphone", nationalNumber(me.phone()));
        log.info("SF: account form filled. YOURS: password ×2, privacy statement ('Lire et accepter'), "
                + "and any question left empty above.");
    }

    /**
     * The questions, mapped from the real Capgemini form (logged in, 17/12/2026): every dropdown is an
     * input[role=combobox] whose accessible name (aria-label) is the full question, and whose options are loaded
     * from the server when it opens (picklistControllerProxy). So: find it by a piece of its name, open it, WAIT
     * for the option, click it. Already answered = left as is. Your standing answers: jobpilot.apply.answers.*.
     */
    private void answerQuestions(Page page) {
        fillIfEmpty(page.getByRole(AriaRole.TEXTBOX, new Page.GetByRoleOptions().setName("Numéro de téléphone")),
                nationalNumber(me.phone()));
        chooseCombo(page, "Pays de résidence", "France");
        chooseCombo(page, "autorisé(e) à travailler", answers.workAuthorized());
        chooseCombo(page, "salarié (e) chez", "Non");   // never worked at Capgemini/Atos (your work history)
        chooseCombo(page, "J’ai un handicap", answers.disability());
        if (!answers.genderDataConsent().isBlank()) {
            chooseCombo(page, "concernant mon genre", answers.genderDataConsent());
            if (answers.genderDataConsent().equalsIgnoreCase("Oui")) {
                chooseCombo(page, "Comment vous identifiez-vous", genderFr(me.gender()));
            }
        }
        chooseCombo(page, "contacté(e) via WhatsApp", answers.whatsapp());
        if (answers.notifications()) {
            for (String name : new String[] {"Recevoir les notifications de publication", "En savoir plus sur les opportunités"}) {
                Locator box = page.getByRole(AriaRole.CHECKBOX, new Page.GetByRoleOptions().setName(name)).locator("visible=true");
                try {
                    if (box.count() > 0 && !box.first().isChecked()) {
                        box.first().check(new Locator.CheckOptions().setTimeout(3000));
                    }
                } catch (RuntimeException e) {
                    log.info("SF: couldn't tick '{}', tick it yourself.", name);
                }
            }
        }
    }

    private static void fillIfEmpty(Locator box, String value) {
        Locator visible = box.locator("visible=true");
        if (value != null && !value.isBlank() && visible.count() > 0 && visible.first().inputValue().isBlank()) {
            visible.first().fill(value);
        }
    }

    private static void chooseCombo(Page page, String namePiece, String option) {
        if (option == null || option.isBlank()) {
            return;   // no standing answer: yours to give
        }
        Locator combo = page.getByRole(AriaRole.COMBOBOX, new Page.GetByRoleOptions().setName(namePiece))
                .locator("visible=true");
        if (combo.count() == 0) {
            return;   // this company doesn't ask it
        }
        Locator c = combo.first();
        try {
            if (!c.isEditable() || "true".equals(c.getAttribute("aria-disabled"))) {
                log.info("SF: '{}…' is disabled (opens only after another answer), left empty.", namePiece);
                return;
            }
            String current = c.inputValue().strip();
            if (!current.isEmpty() && !current.equalsIgnoreCase("Aucune sélection")) {
                log.info("SF: '{}…' already = {}, kept.", namePiece, current);
                return;
            }
            c.click();
            Locator opt = page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName(option).setExact(true))
                    .locator("visible=true");
            opt.first().waitFor(new Locator.WaitForOptions().setTimeout(8000));   // options come from the server
            opt.first().click();
            page.waitForTimeout(500);
            log.info("SF: '{}…' = {}", namePiece, option);
        } catch (RuntimeException e) {
            page.keyboard().press("Escape");
            log.info("SF: couldn't answer '{}…' with '{}', answer it yourself.", namePiece, option);
        }
    }

    static String genderFr(String gender) {
        String g = gender == null ? "" : gender.strip().toLowerCase(Locale.ROOT);
        return switch (g) {
            case "male", "homme", "m" -> "Homme";
            case "female", "femme", "f" -> "Femme";
            default -> "";
        };
    }

    /** Like chooseAfterLabel, but the question is found by a piece of its text (contains, not starts-with). */
    private static void chooseAfterText(Page page, String piece, String optionText) {
        if (optionText == null || optionText.isBlank()) {
            return;
        }
        try {
            String test = "contains(normalize-space(.), \"" + piece + "\")";
            Locator target = inRow(page, test, "xpath=.//select")
                    .or(inRow(page, test, "xpath=.//*[@role='combobox' or @aria-haspopup='listbox']"));
            if (target.count() == 0) {
                return;
            }
            Locator first = target.first();
            if (!first.isEnabled()) {
                log.info("SF: '{}…' is disabled on this form (it opens only after another answer), left empty.", piece);
                return;
            }
            if ("SELECT".equalsIgnoreCase(String.valueOf(first.evaluate("e => e.tagName")))) {
                first.selectOption(new com.microsoft.playwright.options.SelectOption().setLabel(optionText));
            } else {
                first.click(new Locator.ClickOptions().setTimeout(3000));
                page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName(optionText).setExact(true))
                        .locator("visible=true").first().click(new Locator.ClickOptions().setTimeout(3000));
            }
            log.info("SF: '{}…' = {}", piece, optionText);
        } catch (RuntimeException e) {
            log.info("SF: couldn't answer '{}…' with '{}', answer it yourself.", piece, optionText);
        }
    }

    /** +33 7 59 36 26 68 → 759362668 (the country code is chosen separately). */
    static String nationalNumber(String phone) {
        if (phone == null) {
            return "";
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.startsWith("33") && digits.length() == 11) {
            digits = digits.substring(2);
        }
        return digits.startsWith("0") ? digits.substring(1) : digits;
    }

    /**
     * The form is a table: each question is one row (label cell + field cell). The field is searched ONLY in the
     * label's row, so a wrong match can't land on the next question (17/12/2026: an answer ended up in the
     * gender-consent dropdown). No row found = nothing done.
     */
    private static Locator inRow(Page page, String labelXpathTest, String what) {
        return page.locator("xpath=//*[" + labelXpathTest + "][not(*[" + labelXpathTest + "])]/ancestor::tr[1]")
                .first().locator(what).locator("visible=true");
    }

    private static Locator afterLabel(Page page, String label, String what) {
        return inRow(page, "starts-with(normalize-space(.), '" + label + "')", what);
    }

    private static void fillAfterLabel(Page page, String label, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        try {
            Locator box = afterLabel(page, label, "xpath=.//input[not(@type='hidden') and not(@type='password') and not(@type='checkbox')]");
            if (box.count() > 0 && box.first().inputValue().isBlank()) {
                box.first().fill(value);
            }
        } catch (RuntimeException e) {
            log.info("SF: couldn't fill '{}', fill it yourself.", label);
        }
    }

    /** A native select (option value or label), or a SuccessFactors dropdown (click, then the option text). */
    private static void chooseAfterLabel(Page page, String label, String value, String optionText) {
        try {
            Locator select = afterLabel(page, label, "xpath=.//select");
            Locator combo = afterLabel(page, label, "xpath=.//*[@role='combobox' or @aria-haspopup='listbox']");
            Locator first = select.or(combo);
            if (first.count() == 0) {
                return;
            }
            Locator target = first.first();
            if (!target.isEnabled()) {
                return;
            }
            if ("select".equalsIgnoreCase(String.valueOf(target.evaluate("e => e.tagName")))) {
                try {
                    target.selectOption(value != null ? value : optionText);
                } catch (RuntimeException e) {
                    target.selectOption(new com.microsoft.playwright.options.SelectOption().setLabel(optionText));
                }
            } else {
                target.click(new Locator.ClickOptions().setTimeout(3000));
                page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName(optionText).setExact(true))
                        .locator("visible=true").first().click(new Locator.ClickOptions().setTimeout(3000));
            }
        } catch (RuntimeException e) {
            log.info("SF: couldn't choose '{}' for '{}', choose it yourself.", optionText, label);
        }
    }

    /** Only for internships, only if you set jobpilot.apply.internship-salary, only if the box is empty. */
    private void fillSalary(Page page, boolean internship) {
        Locator box = page.getByRole(AriaRole.TEXTBOX, new Page.GetByRoleOptions().setName("Prétentions Salariales"));
        if (box.count() == 0) {
            return;
        }
        if (!internship || internshipSalary.isEmpty()) {
            log.info("SF: 'Prétentions salariales' left to you ({}).",
                    internship ? "jobpilot.apply.internship-salary not set" : "not an internship");
            return;
        }
        if (box.first().inputValue().isBlank()) {
            box.first().fill(internshipSalary);
            log.info("SF: 'Prétentions salariales' = {} (internship)", internshipSalary);
        }
    }

    private static void selectIfPresent(Page page, String label, String value) {
        Locator select = page.getByLabel(label);
        if (select.count() > 0) {
            try {
                select.first().selectOption(value);
            } catch (RuntimeException e) {
                log.info("SF: could not set {} = {}, set it yourself.", label, value);
            }
        }
    }

    private static boolean alreadyApplied(Page page) {
        return page.getByText(Pattern.compile("d[ée]j[àa] postul[ée]", Pattern.CASE_INSENSITIVE)).count() > 0;
    }

    /** Waits for the success page after YOUR click on "Postuler". */
    private void waitForSubmit(Page page, Long offerId, Long letterId, String offerUrl) {
        long deadline = System.currentTimeMillis() + SUBMIT_WAIT_MINUTES * 60_000L;
        while (System.currentTimeMillis() < deadline) {
            if (page.isClosed()) {
                log.info("SF: page closed before the confirmation; nothing marked.");
                return;
            }
            if (page.getByText(SUCCESS_TEXT).count() > 0) {
                log.info("SF: application sent.");
                done(offerId, letterId, offerUrl, "SF: submitted (confirmation page)");
                return;
            }
            page.waitForTimeout(2000);
        }
        log.info("SF: no confirmation after {} minutes; nothing marked. If you submitted: "
                + "POST /api/offers/{}/applied", SUBMIT_WAIT_MINUTES, offerId);
    }

    private void done(Long offerId, Long letterId, String offerUrl, String note) {
        if (offerId != null) {
            Matcher m = ATOS_JOB_ID.matcher(offerUrl);
            try {
                applications.markApplied(offerId, m.find() ? "atos-" + m.group(1) : null, note);
            } catch (RuntimeException e) {
                log.warn("SF: could not mark offer {} applied: {}", offerId, e.getMessage());
            }
        }
        if (letterId != null && note.contains("submitted")) {
            letters.findByIdWithOffer(letterId).ifPresent(l -> {
                if (l.getStatus() == LetterStatus.APPROVED) {
                    l.markSent();
                    letters.save(l);
                    log.info("SF: letter {} marked SENT", letterId);
                }
            });
        }
    }
}
