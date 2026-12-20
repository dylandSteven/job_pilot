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
        ReadyForm f = fillReady(offerUrl, offerId, letterId, message);
        if (f != null) {
            waitForResult(f.page(), offerId, letterSetFor(f) ? letterId : null);
        }
    }

    private final java.util.Map<Page, Boolean> letterSet = new java.util.WeakHashMap<>();

    private boolean letterSetFor(ReadyForm f) {
        return Boolean.TRUE.equals(letterSet.get(f.page()));
    }

    /** Checks the letter (approved) and returns the text for the message box. Throws before anything opens. */
    public String prepareMessage(Long letterId) {
        if (letterId == null) {
            return null;
        }
        Letter letter = letters.findByIdWithOffer(letterId)
                .orElseThrow(() -> new IllegalArgumentException("No letter " + letterId));
        if (letter.getStatus() != LetterStatus.APPROVED) {
            throw new IllegalArgumentException("Letter " + letterId + " is " + letter.getStatus() + ", not APPROVED");
        }
        return asMessage(letter.getBody());
    }

    /**
     * 20/12/2026 (Mon Campus): for an offer you already applied to, Hellowork shows the toast "Vous avez déjà postulé
     * à cette offre" and sends you to the SEARCH page (/emploi/recherche.html) instead of the form, sometimes only
     * after the click on Postuler. Then the offer is marked APPLIED in JobPilot and the tab closed.
     */
    private boolean alreadyAppliedHere(Page page, Long offerId) {
        boolean toast = page.getByText("Vous avez déjà postulé").count() > 0;
        boolean sentToSearch = page.url().contains("/emploi/recherche");
        if (!toast && !sentToSearch) {
            return false;
        }
        log.info("Hellowork: offer {} already applied on Hellowork ({}): marked APPLIED, tab closed.", offerId,
                toast ? "toast" : "redirected to search");
        if (offerId != null) {
            applications.markApplied(offerId, null, "Hellowork says already applied");
        }
        page.close();
        return true;
    }

    /** True when Hellowork shows its "sent" page (20/12/2026: /bounce/skills?origin=ResponseOffer). */
    static boolean isSentPage(Page page) {
        return page.url().contains("/bounce/") || page.url().contains("origin=ResponseOffer")
                || page.getByText(SENT).count() > 0;
    }

    /** Thrown by fillReady when the offer has no Hellowork form and goes to the company's site. */
    public static class RecruiterSite extends RuntimeException {
        RecruiterSite() {
            super("applies on the recruiter's site", null, false, false);
        }
    }

    /** Fills the Hellowork form in a new tab and returns it, ready for your click (does not wait). */
    public ReadyForm fillReady(String offerUrl, Long offerId, Long letterId, String message) {
        log.info("Hellowork: start (offer {}, letter {})", offerId, letterId == null ? "NONE" : letterId);
        Page page = browser.context().newPage();
        page.navigate(offerUrl.replaceAll("#.*$", "") + "#postuler");
        browser.front(page);
        page.waitForTimeout(2000);

        if (alreadyAppliedHere(page, offerId)) {
            return null;
        }
        if (ExpiredOffer.says(page)) {
            log.info("Hellowork: offer {} is no longer available: marked EXPIRED, tab closed.", offerId);
            if (offerId != null) {
                applications.changeStatus(offerId, com.dyland.jobpilot.offer.ApplicationStatus.EXPIRED,
                        "Hellowork: offer no longer available");
            }
            page.close();
            return null;
        }
        Locator firstName = page.getByPlaceholder("Votre prénom");
        if (firstName.count() == 0 || !firstName.first().isVisible()) {
            Locator postuler = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(Pattern.compile("^Postuler")))
                    .or(page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(Pattern.compile("^Postuler"))));
            Locator visible = postuler.locator("visible=true");
            if (visible.count() > 0) {
                try {
                    visible.first().click(new Locator.ClickOptions().setTimeout(5000));
                    page.waitForTimeout(2500);
                    if (alreadyAppliedHere(page, offerId)) {
                        return null;
                    }
                } catch (RuntimeException e) {
                    log.info("Hellowork: couldn't click 'Postuler', click it yourself.");
                }
            }
        }
        // 20/12/2026 (Generali): no Hellowork form at all, only the box "Finalisez votre candidature sur le site du
        // recruteur". That application happens on the company's site: hand it to the SuccessFactors filler.
        if (page.getByPlaceholder("Votre prénom").count() == 0
                && page.getByText("Personnaliser mon message au recruteur").count() == 0
                && page.locator("button:has-text('Postuler sur le site du recruteur'), "
                        + "a:has-text('Postuler sur le site du recruteur')").count() > 0) {
            log.info("Hellowork: offer {} continues on the recruiter's site: handing it to the SuccessFactors filler.",
                    offerId);
            page.close();
            throw new RecruiterSite();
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
        letterSet.put(page, messageSet[0]);
        Long sentLetter = messageSet[0] ? letterId : null;
        return new ReadyForm(offerId, "Hellowork", page, HelloworkFormFiller::isSentPage, () -> {
            if (offerId != null) {
                applications.markApplied(offerId, null, "Hellowork: sent (confirmation page)");
            }
            if (sentLetter != null) {
                letters.findByIdWithOffer(sentLetter).ifPresent(l -> {
                    if (l.getStatus() == LetterStatus.APPROVED) {
                        l.markSent();
                        letters.save(l);
                    }
                });
            }
        });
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
            // Seen 20/12/2026 (AG2R): after sending, Hellowork goes to /fr-fr/bounce/skills?origin=ResponseOffer
            // ("Enrichissez votre profil") with a green confirmation toast.
            boolean sentPage = page.url().contains("/bounce/") || page.url().contains("origin=ResponseOffer");
            if (sentPage || page.getByText(SENT).count() > 0) {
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
            try {
                page.waitForTimeout(2000);
            } catch (RuntimeException e) {
                log.info("Hellowork: tab closed; offer {} not marked.", offerId);
                return;
            }
        }
        log.info("Hellowork: no confirmation recognised after {} minutes (started on {}). If you sent it: "
                + "POST /api/offers/{}/applied — and tell me the confirmation text.", WAIT_MINUTES, start, offerId);
    }
}
