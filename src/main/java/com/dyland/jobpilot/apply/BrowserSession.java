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

    /** Starts a long task (a form filler) on the browser thread and returns at once. */
    public void runInBackground(Runnable task) {
        browserThread.submit(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("Browser task stopped: {}", e.getMessage());
            }
        });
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
