package com.dyland.jobpilot.ingest.parser;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hellowork alert links are tracking links:
 * {@code https://emails.hellowork.com/clic/<campaign>/<n>/<hash>/<payload>}
 * where payload = URL-safe Base64 of "your-email 🪢 real-url", e.g.
 * "you@gmail.com🪢https://www.hellowork.com/fr-fr/emplois/86078402.html?utm_source=...".
 *
 * <p>The payload contains your email address: never store these links, only the offer id.
 */
final class HelloworkLinkDecoder {

    private static final Pattern CLIC = Pattern.compile("emails\\.hellowork\\.com/clic/[^/]+/\\d+/[^/]+/([A-Za-z0-9_-]+)");
    private static final String SEPARATOR = "🪢";   // 🪢 (U+1FAA2), between email and URL
    static final Pattern OFFER_ID = Pattern.compile("hellowork\\.com/[a-z-]+/emplois/(\\d+)\\.html");

    private HelloworkLinkDecoder() {
    }

    /** The real hellowork.com URL behind a tracking link, if it is one. */
    static Optional<String> realUrl(String href) {
        Matcher m = CLIC.matcher(href);
        if (!m.find()) {
            return Optional.empty();
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(m.group(1)), StandardCharsets.UTF_8);
            int i = decoded.indexOf(SEPARATOR);
            return Optional.of(i >= 0 ? decoded.substring(i + SEPARATOR.length()) : decoded);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Offer id from a tracking link or a plain hellowork.com/.../emplois/123.html link. */
    static Optional<String> offerId(String href) {
        String url = realUrl(href).orElse(href);
        Matcher m = OFFER_ID.matcher(url);
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }
}
