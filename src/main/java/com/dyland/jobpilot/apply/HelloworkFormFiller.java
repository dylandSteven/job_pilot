package com.dyland.jobpilot.apply;

import com.dyland.jobpilot.apply.ThalesFormFiller.ApplicantInfo;
import com.dyland.jobpilot.letter.Letter;
import com.dyland.jobpilot.letter.LetterRepository;
import com.dyland.jobpilot.letter.LetterStatus;
import com.dyland.jobpilot.offer.ApplicationService;
import com.microsoft.playwright.FileChooser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.util.regex.Pattern;

/**
 * Fills the Hellowork application form (hellowork.com/.../emplois/<id>.html#postuler), seen on 17/12/2026:
 * Prénom, Nom, Email, CV ("Ajouter mon CV"), "Personnaliser mon message au recruteur" (the letter as text).
 *
 * <p>Your decision (17/12/2026), knowing Hellowork's CGU call automated software accessing the site
 * "non-legitimate users": the filler only fills YOUR own data at human pace, one offer at a time, no scraping.
 * It NEVER ticks "J'accepte de créer un compte… CGU" (that's your agreement to give) and NEVER clicks
 * "Continuer ma candidature". Risk accepted by you: Hellowork could limit your account.
 *
 * <p>Two kinds of offers: the form sends the application on Hellowork, or ("postulez sur le site du recruteur")
 * it only creates the account and sends you to the company's site; then the filler stops and logs that site.
 */
@Component
public class HelloworkFormFiller {

    private static final Logger log = LoggerFactory.getLogger(HelloworkFormFiller.class);

    private static final int WAIT_MINUTES = 30;
    // Guess until we see the real confirmation page: tell me its text and I'll make it exact.
    private static final Pattern SENT = Pattern.compile("candidature (a bien été |a été |est )?envoy[ée]e|merci pour votre candidature",
            Pattern.CASE_INSENSITIVE);

    private final BrowserSession browser;
    private final ApplicantInfo me;
    private final ApplicationService applications;
    private final LetterRepository letters;

    public HelloworkFormFiller(BrowserSession browser, ApplicantInfo me, ApplicationService applications,
                               LetterRepository letters) {
        this.browser = browser;
        this.me = me;
        this.applications = applications;
        this.letters = letters;
    }

    public void start(String offerUrl, Long offerId, Long letterId) {
        if (!offerUrl.contains("hellowork.com")) {
            throw new IllegalArgumentException("Not a Hellowork offer URL: " + offerUrl);
        }
        if (!Files.isReadable(me.cvFile())) {
            throw new IllegalArgumentException("CV not found: " + me.cvFile() + " (set jobpilot.apply.cv-file)");
        }
        String message = null;
        if (letterId != null) {
            Letter letter = letters.findByIdWithOffer(letterId)
                    .orElseThrow(() -> new IllegalArgumentException("No letter " + letterId));
            if (letter.getStatus() != LetterStatus.APPROVED) {
                throw new IllegalArgumentException("Letter " + letterId + " is " + letter.getStatus()
                        + (letter.getStatus() == LetterStatus.SENT ? ": already sent, write a new one."
                        : ": read it and approve it first (POST /api/letters/" + letterId + "/approve)"));
            }
            message = asMessage(letter.getBody());
        }
        String text = message;
        browser.runInBackground(() -> fill(offerUrl, offerId, letterId, text));
    }

    private void fill(String offerUrl, Long offerId, Long letterId, String message) {
        log.info("Hellowork: start (offer {}, letter {})", offerId, letterId == null ? "NONE" : letterId);
        Page page = browser.context().newPage();
        page.navigate(offerUrl.replaceAll("#.*$", "") + "#postuler");
        page.bringToFront();
        page.waitForTimeout(2000);

        Locator firstName = page.getByPlaceholder("Votre prénom");
        if (firstName.count() == 0 || !firstName.first().isVisible()) {
            Locator postuler = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(Pattern.compile("^Postuler")))
                    .or(page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(Pattern.compile("^Postuler"))));
            Locator visible = postuler.locator("visible=true");
            if (visible.count() > 0) {
                try {
                    visible.first().click(new Locator.ClickOptions().setTimeout(5000));
                    page.waitForTimeout(1500);
                } catch (RuntimeException e) {
                    log.info("Hellowork: couldn't click 'Postuler', click it yourself.");
                }
            }
        }
        boolean signedIn = firstName.count() == 0;
        if (signedIn) {
            log.info("Hellowork: no name/email form (signed in already?). I only add the CV and the message if I find them.");
        }

        step("first name", () -> fillIfEmpty(page.getByPlaceholder("Votre prénom"), me.givenName()));
        step("last name", () -> fillIfEmpty(page.getByPlaceholder("Votre nom"), me.familyName()));
        step("email", () -> fillIfEmpty(page.getByPlaceholder("contactezmoi@vite.com"), me.email()));
        step("CV", () -> uploadCv(page));
        boolean[] messageSet = {false};
        if (message != null) {
            step("message", () -> messageSet[0] = writeMessage(page, message));
        }
        boolean recruiterSite = page.getByText("sur le site du recruteur").count() > 0;
        log.info("Hellowork: done. Now YOU: {}tick the CGU box if it's there, check, click 'Continuer ma candidature'.",
                recruiterSite ? "(this offer continues on the company's site) " : "");
        if (message != null && !messageSet[0]) {
            log.warn("Hellowork: the letter is NOT in the message box. Paste it yourself: "
                    + "curl -s http://localhost:8080/api/letters/{}/text | pbcopy", letterId);
        }
        waitForResult(page, offerId, messageSet[0] ? letterId : null);
    }

    private static void step(String name, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage().lines().findFirst().orElse("");
            log.warn("Hellowork: step '{}' failed ({}), do it yourself.", name, msg);
        }
    }

    private static void fillIfEmpty(Locator box, String value) {
        if (box.count() > 0 && value != null && !value.isBlank() && box.first().inputValue().isBlank()) {
            box.first().fill(value);
        }
    }

    private void uploadCv(Page page) {
        Locator input = page.locator("input[type=file]");
        if (input.count() > 0) {
            input.first().setInputFiles(me.cvFile());   // works on a hidden input, no click needed
        } else {
            Locator button = page.getByText("Ajouter mon CV");
            if (button.count() == 0) {
                log.info("Hellowork: no CV button (CV already in your account?).");
                return;
            }
            FileChooser chooser = page.waitForFileChooser(() -> button.first().click());
            chooser.setFiles(me.cvFile());
        }
        page.waitForTimeout(2000);
        log.info("Hellowork: CV added ({})", me.cvFile().getFileName());
    }

    private boolean writeMessage(Page page, String message) {
        Locator toggle = page.getByText("Personnaliser mon message au recruteur");
        if (toggle.count() == 0) {
            log.info("Hellowork: no message box on this form (company-site offer?).");
            return false;
        }
        Locator box = page.locator("textarea").locator("visible=true");
        if (box.count() == 0) {
            toggle.first().click();
            page.waitForTimeout(800);
        }
        if (box.count() == 0) {
            return false;
        }
        box.first().fill(message);
        String written = box.first().inputValue();
        if (written.length() < message.length()) {
            log.warn("Hellowork: the message box kept {} of {} characters (length limit). Shorten the letter.",
                    written.length(), message.length());
        }
        log.info("Hellowork: letter written in the message box ({} characters)", written.length());
        return true;
    }

    /** The message box is the letter without its "Objet :" line (the form already says which offer). */
    static String asMessage(String body) {
        return body.strip().replaceFirst("(?i)^(objet|asunto|subject)\\s*:[^\\n]*\\n+", "").strip();
    }

    /** Waits for the confirmation after YOUR click, or for the company's site. */
    private void waitForResult(Page page, Long offerId, Long letterId) {
        String start = page.url();
        long deadline = System.currentTimeMillis() + WAIT_MINUTES * 60_000L;
        while (System.currentTimeMillis() < deadline) {
            if (page.isClosed()) {
                log.info("Hellowork: page closed; nothing marked.");
                return;
            }
            if (!page.url().contains("hellowork.com")) {
                log.info("Hellowork: you are now on the company's site ({}). Nothing marked: finish there, then "
                        + "POST /api/offers/{}/applied. Send me that address if you want a filler for it.",
                        page.url().replaceAll("^https?://([^/]+).*", "$1"), offerId);
                return;
            }
            if (page.getByText(SENT).count() > 0) {
                log.info("Hellowork: application sent (page: {}).", page.url());
                if (offerId != null) {
                    applications.markApplied(offerId, null, "Hellowork: sent (confirmation page)");
                }
                if (letterId != null) {
                    letters.findByIdWithOffer(letterId).ifPresent(l -> {
                        l.markSent();
                        letters.save(l);
                        log.info("Hellowork: letter {} marked SENT", letterId);
                    });
                }
                return;
            }
            page.waitForTimeout(2000);
        }
        log.info("Hellowork: no confirmation recognised after {} minutes (started on {}). If you sent it: "
                + "POST /api/offers/{}/applied — and tell me the confirmation text.", WAIT_MINUTES, start, offerId);
    }
}
