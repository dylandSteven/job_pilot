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
    /** One application to fill: everything the filler needs, checked before the browser starts. */
    public record Job(String url, String source, Long offerId, Long letterId, Path letterPdf, boolean internship) {
    }

    /** A filled form waiting for YOUR click on Postuler. */
    private record Filled(Job job, Page page, String formUrl, boolean letterAttached) {
    }

    public void start(String offerUrl, String source, Long offerId, Long letterId, boolean internship) {
        Job job = prepare(offerUrl, source, offerId, letterId, internship);
        browser.runInBackground(() -> {
            Filled f = fillOne(job);
            if (f != null) {
                log.info("SF: done. Now YOU: check every section and click 'Postuler'.");
                watch(List.of(f));
            }
        });
    }

    /**
     * Batch (your workflow, 17/12/2026): fills ALL the forms one after another, each in its own tab, without
     * waiting for you; then you review the tabs one by one and click Postuler in each. Every tab is watched:
     * the confirmation marks THAT tab's offer APPLIED and its letter SENT. A tab closed without submitting
     * marks nothing.
     */
    public void startBatch(List<Job> jobs) {
        browser.runInBackground(() -> {
            List<Filled> ready = new java.util.ArrayList<>();
            for (int i = 0; i < jobs.size(); i++) {
                Job job = jobs.get(i);
                log.info("SF batch: {}/{} — offer {}", i + 1, jobs.size(), job.offerId());
                try {
                    Filled f = fillOne(job);
                    if (f != null) {
                        ready.add(f);
                    }
                } catch (RuntimeException e) {
                    log.warn("SF batch: offer {} skipped ({})", job.offerId(), e.getMessage());
                }
            }
            log.info("SF batch: {} of {} forms ready. Review each tab and click 'Postuler' (or close the tab to skip). "
                    + "Ready: {}", ready.size(), jobs.size(), ready.stream().map(f -> f.job().offerId()).toList());
            if (!ready.isEmpty()) {
                ready.get(0).page().bringToFront();
                watch(ready);
            }
        });
    }

    /** Checks the letter (approved, not sent) and writes its PDF; throws before anything opens. */
    public Job prepare(String offerUrl, String source, Long offerId, Long letterId, boolean internship) {
        if (offerUrl == null || !offerUrl.startsWith("http")) {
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
        return new Job(offerUrl, source, offerId, letterId, letterPdf, internship);
    }

    /** Opens the offer, reaches the SuccessFactors form, fills it. Does NOT wait for your click. */
    private Filled fillOne(Job job) {
        log.info("SF: start (source {}, letter {}, offer {})", job.source(),
                job.letterPdf() == null ? "NONE" : job.letterPdf().getFileName(),
                job.offerId() == null ? "not tracked" : job.offerId());
        Page page = browser.context().newPage();
        page.navigate(job.url());
        browser.front(page);
        if (ExpiredOffer.says(page)) {
            expired(job.offerId(), page);
            return null;
        }
        if (!isSuccessFactors(page.url())) {
            log.info("SF: this is the {} page. I continue once the company's SuccessFactors page opens.", host(page.url()));
            clickApplyNow(page);
            helloworkSaidApplied = false;
            offerExpired = false;
            Page start = page;
            page = waitForAtosPage(page);
            if (page == null) {
                if (offerExpired) {
                    expired(job.offerId(), start);
                } else if (helloworkSaidApplied) {
                    done(job.offerId(), null, job.url(), "Hellowork says already applied");
                    log.info("SF: offer {} marked APPLIED (Hellowork already had your application).", job.offerId());
                } else {
                    log.warn("SF: no SuccessFactors page for offer {}, skipped.", job.offerId());
                }
                return null;
            }
            browser.front(page);
            page.waitForLoadState();
        }
        String formUrl = page.url();

        if (alreadyApplied(page)) {
            log.info("SF: you already applied to offer {}.", job.offerId());
            done(job.offerId(), null, formUrl, "SF: already applied");
            return null;
        }
        Locator postuler = page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Postuler »"));
        if (postuler.count() > 0) {
            postuler.first().click();
        }
        if (!waitForForm(page)) {
            log.warn("SF: application form not reached for offer {}, skipped.", job.offerId());
            return null;
        }
        if (alreadyApplied(page)) {
            log.info("SF: you already applied to offer {}.", job.offerId());
            done(job.offerId(), null, formUrl, "SF: already applied");
            return null;
        }
        page.waitForTimeout(1500);

        Page form = page;
        boolean[] letterAttached = {false};
        step("CV", () -> uploadCvIfMissing(form));
        step("cover letter", () -> letterAttached[0] = replaceLetter(form, job.letterPdf()));
        step("source", () -> answerSource(form, job.source()));
        step("currency", () -> selectIfPresent(form, "Currency", "EUR"));
        step("salary", () -> fillSalary(form, job.internship()));
        step("account e-mail", () -> fillAccountEmail(form));
        step("questions", () -> answerQuestions(form));

        if (job.letterPdf() != null && !letterAttached[0]) {
            log.warn("SF: offer {}: the cover letter is NOT attached. Attach {} yourself BEFORE clicking Postuler.",
                    job.offerId(), job.letterPdf());
        }
        log.info("SF: offer {} ready in its tab.", job.offerId());
        return new Filled(job, page, formUrl, letterAttached[0]);
    }

    /** For the mixed batch: fills one SuccessFactors form and returns it, ready for your click. */
    public ReadyForm fillReady(Job job) {
        Filled f = fillOne(job);
        if (f == null) {
            return null;
        }
        return new ReadyForm(job.offerId(), "SuccessFactors", f.page(),
                p -> p.getByText(SUCCESS_TEXT).count() > 0,
                () -> done(job.offerId(), f.letterAttached() ? job.letterId() : null, f.formUrl(),
                        "SF: submitted (confirmation page)"));
    }

    /** Watches the ready tabs until each is submitted (marked) or closed (nothing marked). Up to 2 hours. */
    private void watch(List<Filled> ready) {
        List<Filled> open = new java.util.ArrayList<>(ready);
        long deadline = System.currentTimeMillis() + 120 * 60_000L;
        while (!open.isEmpty() && System.currentTimeMillis() < deadline) {
            Page ticker = null;
            for (java.util.Iterator<Filled> it = open.iterator(); it.hasNext(); ) {
                Filled f = it.next();
                if (f.page().isClosed()) {
                    log.info("SF: tab of offer {} closed without confirmation: nothing marked.", f.job().offerId());
                    it.remove();
                } else if (f.page().getByText(SUCCESS_TEXT).count() > 0) {
                    log.info("SF: offer {} sent.", f.job().offerId());
                    done(f.job().offerId(), f.letterAttached() ? f.job().letterId() : null, f.formUrl(),
                            "SF: submitted (confirmation page)");
                    it.remove();
                } else {
                    ticker = f.page();
                }
            }
            if (ticker != null) {
                try {
                    ticker.waitForTimeout(2000);
                } catch (RuntimeException e) {
                    // that tab was closed during the wait (21:15:34, 20/12/2026: it stopped the whole watch): go on
                }
            }
        }
        if (!open.isEmpty()) {
            log.info("SF: stopped watching after 2 hours; not marked: {}", open.stream().map(f -> f.job().offerId()).toList());
        }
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
        String host = host(page.url());
        if (host != null && host.contains("hellowork.com")) {
            // Your decision (17/12/2026): the robot clicks Hellowork's button too. ONLY this exact button
            // (mapped: BUTTON "Postuler sur le site du recruteur"); a looser match opened the photo gallery.
            // Two elements carry this text (17/12/2026): the top one only scrolls to "#postuler", the one in the
            // "Finalisez votre candidature" box opens the recruiter's site in a new tab. Try the box one (last)
            // first, then the others, until a new tab opens.
            page.waitForLoadState();
            // The recording shows it as a LINK ("Postuler sur le site du…"); the field map showed a BUTTON too.
            Locator go = page.locator("button:has-text('Postuler sur le site du recruteur'), "
                    + "a:has-text('Postuler sur le site du recruteur')").locator("visible=true");
            // The box button only becomes visible AFTER the top link (#postuler) is clicked (17/12/2026), so the
            // visible elements are looked up again after each click: up to 3 rounds, last visible one first.
            int tabs = page.context().pages().size();
            for (int round = 1; round <= 3; round++) {
                int n = go.count();
                if (n == 0) {
                    break;
                }
                try {
                    Locator el = go.nth(n - 1);
                    el.scrollIntoViewIfNeeded();
                    el.click(new Locator.ClickOptions().setTimeout(5000));
                    page.waitForTimeout(2500);
                    if (page.context().pages().size() > tabs || !page.url().contains("hellowork.com")) {
                        log.info("SF: clicked Hellowork's 'Postuler sur le site du recruteur' (round {}).", round);
                        return;
                    }
                } catch (RuntimeException e) {
                    log.info("SF: Hellowork click round {} failed ({}).", round,
                            e.getMessage() == null ? "" : e.getMessage().lines().findFirst().orElse(""));
                }
            }
            // Recording of 17/12/2026: when you're NOT logged in to Hellowork, the click shows Hellowork's own
            // form (Prénom, Nom, Email, CV, CGU box, "Continuer ma candidature") and then an e-mail code
            // ("Chiffre 1 du code"). That's your login: never automated. Once done, Hellowork opens the
            // recruiter's site in a new tab and the filler continues there by itself.
            if (page.getByText("Continuer ma candidature").count() > 0
                    || page.getByRole(AriaRole.TEXTBOX, new Page.GetByRoleOptions().setName("Chiffre 1 du code")).count() > 0) {
                Notifier.needsYou("Hellowork wants you to log in (e-mail code).");
                log.info("SF: Hellowork wants you to log in (form + e-mail code). Do it in the browser: I wait, "
                        + "then I continue on the recruiter's site. Log in once and it won't ask again.");
            } else if (page.getByPlaceholder("Votre prénom").count() > 0
                    || page.getByText("Personnaliser mon message au recruteur").count() > 0) {
                // 20/12/2026 (AG2R): no recruiter's site, the application is sent ON Hellowork.
                log.warn("SF: this offer applies ON Hellowork (its own form), not on a company site. "
                        + "Close this tab and use: POST /api/apply/hellowork -d offerId=… -d letterId=…");
            } else {
                log.info("SF: Hellowork didn't open the recruiter's site yet. Click 'Postuler sur le site du recruteur' "
                        + "in the box yourself; I continue in the new tab.");
            }
            return;
        }
        if (host == null || !host.startsWith("careers.")) {
            log.info("SF: on {}, click its apply button yourself; I continue on the company's site.", host);
            return;
        }
        openApplyNow(page);
    }

    /**
     * Company job page (careers.capgemini.com/job/...): reaches the form behind "Postuler" > "Postuler maintenant".
     * Returns true once it navigated or clicked. 20/12/2026: the link is drawn by the page's script AFTER the load,
     * so one look right after loading found nothing and the tab sat there: now it waits up to 10 s for the link,
     * and waitForAtosPage calls this again every few seconds (5 tries) while the tab is still on the job page.
     * Never touches "Commencer à postuler avec LinkedIn".
     */
    private static boolean openApplyNow(Page page) {
        Locator now = page.locator("a:has-text('Postuler maintenant'), button:has-text('Postuler maintenant'), "
                + "[role=menuitem]:has-text('Postuler maintenant')");
        try {
            try {
                now.first().waitFor(new Locator.WaitForOptions()
                        .setState(com.microsoft.playwright.options.WaitForSelectorState.ATTACHED).setTimeout(10_000));
            } catch (RuntimeException notYet) {
                log.info("SF: 'Postuler maintenant' not on the page yet; I try again in a few seconds.");
                return false;
            }
            // The menu item is a link that exists even while the menu is closed: go to its address directly
            // (same page as clicking). Click through the menu only if it has no usable address.
            String href = now.first().getAttribute("href");
            if (href != null && !href.isBlank() && !href.startsWith("#") && !href.startsWith("javascript")) {
                String target = href.startsWith("http") ? href : java.net.URI.create(page.url()).resolve(href).toString();
                page.navigate(target);
                log.info("SF: opened 'Postuler maintenant' ({}).", host(target));
                return true;
            }
            Locator menu = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Postuler"))
                    .or(page.getByText("Postuler", new Page.GetByTextOptions().setExact(true)))
                    .locator("visible=true");
            if (menu.count() > 0) {
                menu.first().click(new Locator.ClickOptions().setTimeout(5000));
                page.waitForTimeout(800);
            }
            now.first().click(new Locator.ClickOptions().setTimeout(5000).setForce(true));
            log.info("SF: clicked 'Postuler maintenant'.");
            return true;
        } catch (RuntimeException e) {
            log.info("SF: 'Postuler maintenant' try failed ({}).",
                    e.getMessage() == null ? "" : e.getMessage().lines().findFirst().orElse(""));
            return false;
        }
    }

    /** Set by waitForAtosPage when a tab says the offer is gone (browser thread only). */
    private boolean offerExpired;

    private void expired(Long offerId, Page page) {
        if (offerId != null) {
            applications.changeStatus(offerId, com.dyland.jobpilot.offer.ApplicationStatus.EXPIRED,
                    "offer no longer available");
        }
        log.info("SF: offer {} is no longer available: marked EXPIRED.", offerId);
        try {
            if (!page.isClosed()) {
                page.close();
            }
        } catch (RuntimeException ignored) {
            // already gone
        }
    }

    /** Set by waitForAtosPage when Hellowork says this offer was already applied (runs on the browser thread only). */
    private boolean helloworkSaidApplied;

    /**
     * Hellowork's red toast (role="alert", 20/12/2026): "Vous avez déjà postulé à cette offre. Nous ne pouvons pas
     * transmettre une 2ème fois votre candidature au recruteur." It comes with a redirect to the search page.
     */
    static boolean helloworkSaysApplied(Page p) {
        try {
            return p.url().contains("hellowork.com") && (p.getByText("Vous avez déjà postulé").count() > 0
                    || p.url().contains("/emploi/recherche"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean isBotBlock(Page p) {
        try {
            return p.getByText("Access is temporarily restricted").count() > 0
                    || p.getByText("unusual activity from your device").count() > 0
                    || p.title().toLowerCase().contains("captcha");
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean isSuccessFactors(String url) {
        return url.contains("successfactors.") || url.contains("jobs.atos.net");
    }

    /**
     * Waits for a SuccessFactors page among THIS application's tabs: the start tab, or a tab opened after it
     * (Hellowork's redirect tab, the company's tab). Tabs left open from earlier applications are ignored.
     * Safe because only one filler runs at a time (BrowserSession refuses a second one).
     */
    private Page waitForAtosPage(Page start) {
        java.util.Set<Page> before = new java.util.HashSet<>(browser.context().pages());
        before.remove(start);
        // Company job pages we already clicked "Postuler maintenant" on (one try per tab).
        java.util.Map<Page, Integer> tries = new java.util.HashMap<>();
        java.util.Map<Page, Long> nextTry = new java.util.HashMap<>();
        boolean warned = false;
        java.util.Map<Page, Long> otherSiteSince = new java.util.HashMap<>();
        long deadline = System.currentTimeMillis() + LOGIN_WAIT_MINUTES * 60_000L;
        while (System.currentTimeMillis() < deadline) {
            Page ticker = null;
            for (Page p : browser.context().pages()) {
                if (p.isClosed() || before.contains(p)) {
                    continue;
                }
                if (isSuccessFactors(p.url())) {
                    return p;
                }
                if (!p.url().startsWith("about:") && ExpiredOffer.says(p)) {
                    log.info("SF: {} says the offer is no longer available.", host(p.url()));
                    offerExpired = true;
                    p.close();
                    return null;
                }
                if (helloworkSaysApplied(p)) {
                    log.info("SF: Hellowork says you already applied to this offer.");
                    helloworkSaidApplied = true;
                    p.close();
                    return null;
                }
                if (isBotBlock(p)) {
                    // 20/12/2026, Sopra Steria (SmartRecruiters): "Access is temporarily restricted" (DataDome).
                    // The site refuses automated browsers: respect it, never retry or work around it.
                    log.warn("SF: {} blocks automated browsers. Stopping: apply to this offer by hand in your own "
                            + "browser, then POST /api/offers/<id>/applied.", host(p.url()));
                    return null;
                }
                // Hellowork's "Postuler sur le site du recruteur" opens a NEW tab, which redirects to the
                // company's job page (careers.capgemini.com/job/...). Its own "Postuler maintenant" leads to
                // SuccessFactors: click it once, in that new tab.
                String host = host(p.url());
                // 20/12/2026: a recruiter's site that is NOT SuccessFactors (another application system). Waiting
                // 10 minutes there blocked the whole batch: after 45 s, leave the tab open for you and move on.
                boolean otherSite = host != null && !host.contains("hellowork.com") && !host.startsWith("careers.")
                        && !p.url().startsWith("about:");
                if (otherSite) {
                    long since = otherSiteSince.computeIfAbsent(p, k -> System.currentTimeMillis());
                    if (System.currentTimeMillis() - since > 45_000) {
                        Notifier.needsYou("This recruiter's site isn't one I can fill: apply in the open tab.");
                        log.warn("SF: the recruiter's site {} is not SuccessFactors. Its tab stays open: apply there "
                                + "yourself, then 'Applied \u2713' on the apply page. Moving on.", host);
                        return null;
                    }
                }
                // Also the start tab when the offer URL itself is the company's job page. Up to 5 tries per tab,
                // 4 s apart, until the tab leaves the job page (20/12/2026: one try wasn't enough).
                if (host != null && host.startsWith("careers.")
                        && tries.getOrDefault(p, 0) < 5
                        && System.currentTimeMillis() >= nextTry.getOrDefault(p, 0L)) {
                    int n = tries.merge(p, 1, Integer::sum);
                    log.info("SF: tab on {}, opening its application form (try {}).", host, n);
                    browser.front(p);
                    p.waitForLoadState();
                    if (openApplyNow(p)) {
                        tries.put(p, 5);
                    } else {
                        nextTry.put(p, System.currentTimeMillis() + 4000);
                    }
                    if (tries.get(p) >= 5 && !p.url().contains("successfactors") && !warned && !p.isClosed()
                            && host(p.url()) != null && host(p.url()).startsWith("careers.")) {
                        warned = true;
                        Notifier.needsYou("Click 'Postuler' > 'Postuler maintenant' on the company page.");
                        log.info("SF: still on the job page: click 'Postuler' > 'Postuler maintenant' yourself, "
                                + "I continue on the form.");
                    }
                }
                ticker = p;
            }
            if (ticker == null) {
                log.info("SF: this application's tabs were closed: stopping.");
                return null;
            }
            try {
                ticker.waitForTimeout(1000);   // lets Playwright process new-tab events
            } catch (RuntimeException closed) {
                // that tab was closed meanwhile: look again
            }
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
        Notifier.needsYou("Log in on the company's site (the filler is waiting).");
        log.info("SF: log in yourself (e-mail, password, reCAPTCHA) or create this company's account. I wait up to {} minutes.",
                LOGIN_WAIT_MINUTES);
        browser.front(page);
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
        // Atos names it "Lettre de motivation Supprimer le document …", Capgemini "Supprimer le document <file>"
        // (20/12/2026: the 1677 letter stayed on the 1562 form). In the documents block only the cover letter has a
        // trash button (the CV has "Modifier le document"), so any "Supprimer le document" is the old letter.
        Locator old = page.getByRole(AriaRole.BUTTON,
                new Page.GetByRoleOptions().setName(Pattern.compile("Supprimer le document"))).locator("visible=true");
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
        // "Vous avez déjà postulé pour ce poste." (27/12/2026, Capgemini: URL has isApplicationDenied=true)
        return page.url().contains("isApplicationDenied=true")
                || page.getByText(Pattern.compile("d[ée]j[àa] postul[ée]", Pattern.CASE_INSENSITIVE)).count() > 0;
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
