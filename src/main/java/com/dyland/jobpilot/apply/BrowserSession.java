package com.dyland.jobpilot.apply;

import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One visible Chromium window with a persistent profile (~/.jobpilot/browser-profile).
 *
 * <p>Guardrails from the plan: you log in to each site yourself, once, in this window; the profile keeps
 * the session, so no password is ever stored in code or config. The tool fills forms but never submits.
 *
 * <p>Playwright objects are not thread-safe and Spring serves each HTTP request on a different thread,
 * so every Playwright call runs on one dedicated thread ({@link #run}).
 * The browser starts lazily on first use: the app and the tests start without opening a window.
 */
@Component
public class BrowserSession {

    private static final Logger log = LoggerFactory.getLogger(BrowserSession.class);

    private final ExecutorService browserThread = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "playwright");
        t.setDaemon(true);
        return t;
    });

    private final Path profileDir;
    private Playwright playwright;
    private BrowserContext context;

    public BrowserSession(@Value("${jobpilot.browser.profile-dir:${user.home}/.jobpilot/browser-profile}") String profileDir) {
        this.profileDir = Path.of(profileDir);
    }

    /** Opens the URL in a new tab of the JobPilot browser and leaves it open for you. */
    public String open(String url) {
        return run(() -> {
            Page page = context().newPage();
            page.navigate(url);
            page.bringToFront();
            log.info("Opened {}", page.url());
            return page.url();
        });
    }

    /**
     * Quiet mode was tried on 20/12/2026 and REVERTED: Chrome pauses tabs that aren't in front (no animation frames),
     * and Playwright's clicks wait for animation frames, so clicks in background tabs never happened (the Capgemini
     * "Postuler" menu stayed closed). A tab being filled must be in front. Kept as a no-op so callers don't change.
     */
    public void setQuiet(boolean quiet) {
        // intentionally ignored, see above
    }

    /** Brings the tab being filled to the front: needed for clicks to work. */
    public void front(com.microsoft.playwright.Page page) {
        page.bringToFront();
    }

    /** True while a form filler runs: one application at a time (17/12/2026: 6 queued fillers mixed their tabs). */
    private final java.util.concurrent.atomic.AtomicBoolean fillerRunning = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Starts a long task (a form filler) on the browser thread and returns at once.
     * Refused while another filler is still running: finish (or close the tab of) the current application first.
     */
    public void runInBackground(Runnable task) {
        if (!fillerRunning.compareAndSet(false, true)) {
            throw new FillerBusyException("Another application is still being filled. Finish it (click Postuler) "
                    + "or close its tab, then start the next one.");
        }
        browserThread.submit(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("Browser task stopped: {}", e.getMessage());
            } finally {
                fillerRunning.set(false);
                log.info("Filler finished: you can start the next application.");
            }
        });
    }

    public static class FillerBusyException extends RuntimeException {
        public FillerBusyException(String message) {
            super(message);
        }
    }

    /** Runs a task on the browser thread, starting the browser if needed. Used by the site fillers too. */
    public <T> T run(Callable<T> task) {
        try {
            return browserThread.submit(task).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while using the browser", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Browser action failed: " + e.getCause().getMessage(), e.getCause());
        }
    }

    /** Only call from the browser thread (inside run). Starts the browser again if you closed the window. */
    BrowserContext context() {
        if (context == null) {
            if (playwright == null) {
                playwright = Playwright.create();   // first time: downloads Chromium (~150 MB), takes a minute
            }
            log.info("Starting browser with profile {}", profileDir.toAbsolutePath());
            context = playwright.chromium().launchPersistentContext(profileDir,
                    new BrowserType.LaunchPersistentContextOptions()
                            .setHeadless(false)          // you must see it: you log in and you click Submit
                            .setSlowMo(150)              // human pace, gentle with the site
                            .setViewportSize(null));     // use the real window size
            // Closing the window by hand ends the context: forget it, the next call opens a new one.
            context.onClose(c -> context = null);
        }
        return context;
    }

    @PreDestroy
    void close() {
        run(() -> {
            if (context != null) context.close();
            if (playwright != null) playwright.close();
            return null;
        });
        browserThread.shutdown();
    }
}
