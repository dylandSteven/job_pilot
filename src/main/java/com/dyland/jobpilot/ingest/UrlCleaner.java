package com.dyland.jobpilot.ingest;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Unwraps redirect links and strips tracking parameters from alert URLs. */
public final class UrlCleaner {

    private static final Set<String> REDIRECT_PARAMS = Set.of("url", "u", "dest", "destination", "redirect", "target", "r");
    private static final Set<String> TRACKING_PREFIXES = Set.of("utm_", "mc_", "trk", "tracking", "from", "src", "cmp", "campaign", "xtor");

    private UrlCleaner() {
    }

    public static String clean(String href) {
        if (href == null || href.isBlank()) {
            return href;
        }
        String url = href.trim().replace("&amp;", "&");
        String unwrapped = unwrapRedirect(url);
        return stripTracking(unwrapped);
    }

    static String unwrapRedirect(String url) {
        int q = url.indexOf('?');
        if (q < 0) {
            return url;
        }
        for (String pair : url.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = pair.substring(0, eq).toLowerCase();
            if (REDIRECT_PARAMS.contains(key)) {
                String value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                if (value.startsWith("http://") || value.startsWith("https://")) {
                    return value;
                }
            }
        }
        return url;
    }

    static String stripTracking(String url) {
        int q = url.indexOf('?');
        if (q < 0) {
            return url;
        }
        String base = url.substring(0, q);
        String fragmentless = url.substring(q + 1);
        int hash = fragmentless.indexOf('#');
        if (hash >= 0) {
            fragmentless = fragmentless.substring(0, hash);
        }
        List<String> kept = new ArrayList<>();
        for (String pair : fragmentless.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            String key = pair.contains("=") ? pair.substring(0, pair.indexOf('=')).toLowerCase() : pair.toLowerCase();
            boolean tracking = TRACKING_PREFIXES.stream().anyMatch(key::startsWith);
            if (!tracking) {
                kept.add(pair);
            }
        }
        return kept.isEmpty() ? base : base + "?" + String.join("&", kept);
    }

    /** Host of a URL, or empty string if it cannot be parsed. */
    public static String host(String url) {
        try {
            String h = URI.create(url.trim().replace(" ", "%20")).getHost();
            return h == null ? "" : h.toLowerCase();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
