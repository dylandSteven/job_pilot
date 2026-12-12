package com.dyland.jobpilot.ingest.parser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Indeed wraps every link of its emails in https://cts.indeed.com/v3/{payload}/{signature}.
 * The payload is gzip-compressed JSON encoded in URL-safe base64 (that is why it always starts
 * with "H4sI", the base64 form of the gzip magic bytes 1F 8B 08). Decoded, it looks like:
 *
 * <pre>
 * {"u": "https://fr.indeed.com/pagead/clk?...",          real destination
 *  "m": {"clickType": "viewjob", "aggJobId": "1028...",  what the link is, and which job
 *        "accountId": "...", "tk": "..."}}
 * </pre>
 *
 * Footer links decode to clickType "support", "terms", "privacy"... so only "viewjob" means a job.
 */
public final class IndeedLinkDecoder {

    private static final Logger log = LoggerFactory.getLogger(IndeedLinkDecoder.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    // Only the part between /v3/ and the next "/": what follows is a signature, not data.
    private static final Pattern CTS = Pattern.compile("^https?://cts\\.indeed\\.com/v3/([A-Za-z0-9_-]+)");

    private IndeedLinkDecoder() {
    }

    /** What a tracking link really is. Any field may be null if Indeed did not send it. */
    public record DecodedLink(String url, String clickType, String jobId) {

        public boolean isJob() {
            return "viewjob".equals(clickType);
        }
    }

    public static boolean isTrackingLink(String href) {
        return href != null && CTS.matcher(href).find();
    }

    /** Empty when the href is not a cts.indeed.com/v3 link or cannot be decoded (format changed?). */
    public static Optional<DecodedLink> decode(String href) {
        if (href == null) {
            return Optional.empty();
        }
        Matcher m = CTS.matcher(href);
        if (!m.find()) {
            return Optional.empty();
        }
        try {
            // The URL decoder accepts the missing "=" padding that URLs strip off.
            byte[] compressed = Base64.getUrlDecoder().decode(m.group(1));
            String json;
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            JsonNode root = JSON.readTree(json);
            JsonNode meta = root.path("m");
            return Optional.of(new DecodedLink(
                    textOrNull(root.path("u")),
                    textOrNull(meta.path("clickType")),
                    textOrNull(meta.path("aggJobId"))));
        } catch (IllegalArgumentException | IOException e) {
            // Not a crash: the link is simply treated as "not a job". If a whole email yields
            // nothing, it shows up in unparsedEmails and is retried after the parser is fixed.
            log.warn("Could not decode Indeed tracking link ({}): {}", e.getClass().getSimpleName(), e.getMessage());
            return Optional.empty();
        }
    }

    private static String textOrNull(JsonNode node) {
        return node.isMissingNode() || node.isNull() ? null : node.asText();
    }
}
