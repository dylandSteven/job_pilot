package com.dyland.jobpilot.apply;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * macOS sound + notification banner when JobPilot needs you (20/12/2026: the batch works in the background,
 * so you need to hear when it's your turn). Silent (log only) on other systems or if it fails.
 */
public final class Notifier {

    private static final Logger log = LoggerFactory.getLogger(Notifier.class);

    private Notifier() {
    }

    /** Everything ready: "Glass". */
    public static void ready(String message) {
        notify("JobPilot: your turn", message, "Glass");
    }

    /** Stuck until you act (login, a click it couldn't do): "Sosumi". */
    public static void needsYou(String message) {
        notify("JobPilot needs you", message, "Sosumi");
    }

    private static void notify(String title, String message, String sound) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("mac")) {
            return;
        }
        try {
            String safe = message.replace("\\", "").replace("\"", "'");
            new ProcessBuilder("osascript", "-e",
                    "display notification \"" + safe + "\" with title \"" + title + "\" sound name \"" + sound + "\"")
                    .start();
        } catch (Exception e) {
            log.debug("No notification: {}", e.getMessage());
        }
    }
}
