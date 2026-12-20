package com.dyland.jobpilot.apply;

import com.dyland.jobpilot.letter.Letter;
import com.dyland.jobpilot.letter.LetterRepository;
import com.dyland.jobpilot.letter.LetterStatus;
import com.dyland.jobpilot.offer.ApplicationService;
import com.dyland.jobpilot.offer.ContractType;
import com.dyland.jobpilot.offer.Offer;
import com.microsoft.playwright.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Your workflow (20/12/2026): "open all the applications that can be filled, complete the forms, and let me just
 * check and send". Takes the apply queue (NEW offers with an APPROVED letter) whose site has a filler
 * (SuccessFactors: Capgemini/Atos; Hellowork's own form), fills each in its own tab one after another, then
 * watches all tabs: YOUR click on submit in a tab marks THAT offer. Closing a tab = skipped, nothing marked.
 *
 * <p>Not included, ever: LinkedIn offers, sites that block bots (Sopra Steria / SmartRecruiters), unknown sites.
 * Hellowork offers are spaced out (job-board rate limit, plan guardrail).
 */
@Service
public class BatchApplyService {

    private static final Logger log = LoggerFactory.getLogger(BatchApplyService.class);
    private static final long HELLOWORK_PAUSE_MS = 20_000;   // rate limit between two Hellowork offers
    private static final long WATCH_MINUTES = 120;

    private final BrowserSession browser;
    private final SuccessFactorsFormFiller sf;
    private final HelloworkFormFiller hellowork;
    private final LetterRepository letters;
    private final ApplicationService applications;
    private final com.dyland.jobpilot.verdict.VerdictRepository verdicts;

    public BatchApplyService(BrowserSession browser, SuccessFactorsFormFiller sf, HelloworkFormFiller hellowork,
                             LetterRepository letters, ApplicationService applications,
                             com.dyland.jobpilot.verdict.VerdictRepository verdicts) {
        this.browser = browser;
        this.sf = sf;
        this.hellowork = hellowork;
        this.letters = letters;
        this.applications = applications;
        this.verdicts = verdicts;
    }

    /** Set by POST /api/apply/batch/stop: no new form is opened, the watching stops. Open tabs stay as they are. */
    private final java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();

    public void stop() {
        stop.set(true);
        log.info("Batch: stop requested. No new form will be opened; open tabs are left as they are.");
    }

    private record Task(Long offerId, String site, Supplier<ReadyForm> fill) {
    }

    /** Builds the list (checks letters, writes PDFs) then fills in the background. Returns what was taken/skipped. */
    public List<String> start(int limit, List<String> skipped) {
        List<Task> tasks = new ArrayList<>();
        // Best scores first (your choice, 20/12/2026).
        for (Letter l : ManualApplyController.byScore(letters.findByStatusWithOffer(LetterStatus.APPROVED),
                ManualApplyController.scores(verdicts))) {
            Offer o = l.getOffer();
            if (tasks.size() >= limit || o.isApplied() || !o.isFilterPassed()) {
                continue;
            }
            String how = ManualApplyController.how(o);
            if (!applications.sameJobAlreadyApplied(o).isEmpty()) {
                skipped.add(o.getId() + " (same job already applied)");
                continue;
            }
            Long offerId = o.getId();
            Long letterId = l.getId();
            try {
                switch (how) {
                    case "SUCCESSFACTORS" -> {
                        boolean internship = o.getContract() == ContractType.STAGE
                                || o.getTitle().toLowerCase().matches(".*\\b(stage|stagiaire|intern|internship)\\b.*");
                        SuccessFactorsFormFiller.Job job = sf.prepare(o.getUrl(),
                                o.getSource().name().replace("_ALERT", "").toLowerCase(), offerId, letterId, internship);
                        tasks.add(new Task(offerId, "SuccessFactors", () -> sf.fillReady(job)));
                    }
                    case "HELLOWORK" -> {
                        String message = hellowork.prepareMessage(letterId);
                        String url = o.getUrl();
                        boolean internship = o.getContract() == ContractType.STAGE
                                || o.getTitle().toLowerCase().matches(".*\\b(stage|stagiaire|intern|internship)\\b.*");
                        tasks.add(new Task(offerId, "Hellowork", () -> {
                            try {
                                return hellowork.fillReady(url, offerId, letterId, message);
                            } catch (HelloworkFormFiller.RecruiterSite recruiter) {
                                // 20/12/2026 (Generali): Hellowork sends this one to the company's site. Many of
                                // them are SuccessFactors (career2/career5.successfactors.eu): fill it there.
                                return sf.fillReady(sf.prepare(url, "hellowork", offerId, letterId, internship));
                            }
                        }));
                    }
                    default -> skipped.add(offerId + " (" + how + ": Open it from the apply page)");
                }
            } catch (RuntimeException e) {
                skipped.add(offerId + " (" + e.getMessage() + ")");
            }
        }
        if (tasks.isEmpty()) {
            return List.of();
        }
        browser.runInBackground(() -> run(tasks));
        return tasks.stream().map(t -> t.offerId() + " (" + t.site() + ")").toList();
    }

    private void run(List<Task> tasks) {
        stop.set(false);
        browser.setQuiet(true);   // don't steal the screen while filling; the first ready tab comes up at the end
        try {
            runQuietly(tasks);
        } finally {
            browser.setQuiet(false);
        }
    }

    private void runQuietly(List<Task> tasks) {
        List<ReadyForm> ready = new ArrayList<>();
        boolean previousWasHellowork = false;
        for (int i = 0; i < tasks.size(); i++) {
            Task t = tasks.get(i);
            if (stop.get()) {
                log.info("Batch: stopped before offer {} ({} not opened).", t.offerId(), tasks.size() - i);
                break;
            }
            if (previousWasHellowork && "Hellowork".equals(t.site())) {
                sleep(HELLOWORK_PAUSE_MS);
            }
            log.info("Batch {}/{}: offer {} ({})", i + 1, tasks.size(), t.offerId(), t.site());
            try {
                ReadyForm f = t.fill().get();
                if (f != null) {
                    ready.add(f);
                } else {
                    log.warn("Batch: offer {} not ready (see the lines above), skipped.", t.offerId());
                }
            } catch (RuntimeException e) {
                log.warn("Batch: offer {} skipped ({})", t.offerId(),
                        e.getMessage() == null ? e.toString() : e.getMessage().lines().findFirst().orElse(""));
            }
            previousWasHellowork = "Hellowork".equals(t.site());
        }
        log.info("Batch: {} of {} forms READY: {}. Go through the tabs, check, and submit (or close a tab to skip).",
                ready.size(), tasks.size(), ready.stream().map(f -> f.offerId() + " " + f.site()).toList());
        if (!ready.isEmpty()) {
            Notifier.ready(ready.size() + " form(s) ready: check each tab and submit.");
            ready.get(0).page().bringToFront();
            watch(ready);
        }
    }

    /** Marks each tab's offer when its confirmation shows; a closed tab marks nothing. */
    private void watch(List<ReadyForm> ready) {
        List<ReadyForm> open = new ArrayList<>(ready);
        long deadline = System.currentTimeMillis() + WATCH_MINUTES * 60_000L;
        while (!open.isEmpty() && System.currentTimeMillis() < deadline && !stop.get()) {
            Page ticker = null;
            for (Iterator<ReadyForm> it = open.iterator(); it.hasNext(); ) {
                ReadyForm f = it.next();
                try {
                    if (f.page().isClosed()) {
                        log.info("Batch: tab of offer {} closed without confirmation: nothing marked.", f.offerId());
                        it.remove();
                    } else if (f.sent().test(f.page())) {
                        f.onSent().run();
                        log.info("Batch: offer {} SENT and marked APPLIED.", f.offerId());
                        it.remove();
                    } else {
                        ticker = f.page();
                    }
                } catch (RuntimeException e) {
                    ticker = ticker == null && !f.page().isClosed() ? f.page() : ticker;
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
            log.info("Batch: stopped watching; not marked: {}", open.stream().map(ReadyForm::offerId).toList());
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
