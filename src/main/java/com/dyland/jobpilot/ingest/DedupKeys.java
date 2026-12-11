package com.dyland.jobpilot.ingest;

import com.dyland.jobpilot.filter.TextNormalizer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Alert emails wrap every job in a unique tracking link, so the same offer arriving
 * from two alerts (or two boards) would look new each time. We dedup on content instead.
 */
public final class DedupKeys {

    private DedupKeys() {
    }

    public static String of(ParsedOffer offer) {
        String basis = String.join("|",
                TextNormalizer.normalize(offer.title()),
                TextNormalizer.normalize(offer.company()),
                TextNormalizer.normalize(offer.location()));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(basis.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
