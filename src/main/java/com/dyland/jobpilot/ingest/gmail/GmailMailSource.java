package com.dyland.jobpilot.ingest.gmail;

import com.dyland.jobpilot.config.JobPilotProperties;
import com.dyland.jobpilot.ingest.MailSource;
import com.dyland.jobpilot.ingest.ProcessedEmailRepository;
import com.dyland.jobpilot.ingest.RawEmail;
import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.extensions.java6.auth.oauth2.AuthorizationCodeInstalledApp;
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.GmailScopes;
import com.google.api.services.gmail.model.ListMessagesResponse;
import com.google.api.services.gmail.model.Message;
import com.google.api.services.gmail.model.MessagePart;
import com.google.api.services.gmail.model.MessagePartHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Reads job-alert emails with the read-only Gmail scope. The first run opens a browser
 * for the OAuth consent; the refresh token is then stored in tokens-dir (outside the repo).
 */
@Component
@ConditionalOnProperty(prefix = "jobpilot.gmail", name = "enabled", havingValue = "true")
public class GmailMailSource implements MailSource {

    private static final Logger log = LoggerFactory.getLogger(GmailMailSource.class);
    private static final JsonFactory JSON = GsonFactory.getDefaultInstance();
    private static final String USER = "me";

    /** Pause between two message downloads: Gmail allows ~6000 "units"/min/user, one download costs 5. */
    private static final long PAUSE_MS = 100;
    private static final int MAX_TRIES = 5;

    private final JobPilotProperties.Gmail config;
    private final ProcessedEmailRepository processed;
    private volatile Gmail client;

    public GmailMailSource(JobPilotProperties properties, ProcessedEmailRepository processed) {
        this.config = properties.gmail();
        this.processed = processed;
    }

    @Override
    public List<RawEmail> fetchAlerts() {
        try {
            return fetch();
        } catch (com.google.api.client.auth.oauth2.TokenResponseException e) {
            if (e.getDetails() == null || !"invalid_grant".equals(e.getDetails().getError())) {
                throw new IllegalStateException("Could not read alert emails from Gmail", e);
            }
            // The saved login expired or was revoked (Google expires them after 7 days while the OAuth app
            // is in "Testing"). Forget it and log in again: the browser opens the Google consent page.
            log.warn("Gmail login expired or revoked: deleting the saved token, a browser window opens to log in again.");
            forgetSavedLogin();
            try {
                return fetch();
            } catch (IOException | GeneralSecurityException e2) {
                throw new IllegalStateException("Could not read alert emails from Gmail after a new login", e2);
            }
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("Could not read alert emails from Gmail", e);
        }
    }

    private void forgetSavedLogin() {
        synchronized (this) {
            client = null;
        }
        try {
            // FileDataStoreFactory keeps the credential in this file.
            Files.deleteIfExists(Path.of(config.tokensDir(), "StoredCredential"));
        } catch (IOException e) {
            log.warn("Could not delete the saved Gmail token in {}: {}", config.tokensDir(), e.getMessage());
        }
    }

    private List<RawEmail> fetch() throws IOException, GeneralSecurityException {
        {
            Gmail gmail = client();
            List<RawEmail> emails = new ArrayList<>();
            int alreadyRead = 0;
            String pageToken = null;
            do {
                ListMessagesResponse page = gmail.users().messages().list(USER)
                        .setQ(config.query())
                        .setMaxResults((long) Math.min(config.maxMessages(), 100))
                        .setPageToken(pageToken)
                        .execute();
                if (page.getMessages() != null) {
                    for (Message ref : page.getMessages()) {
                        if (emails.size() >= config.maxMessages()) {
                            break;
                        }
                        // Already read in an earlier run: don't download it again (saves Gmail quota).
                        if (processed.existsById(ref.getId())) {
                            alreadyRead++;
                            continue;
                        }
                        emails.add(toRawEmail(download(gmail, ref.getId())));
                    }
                }
                pageToken = page.getNextPageToken();
            } while (pageToken != null && emails.size() < config.maxMessages());
            log.info("Fetched {} new alert emails from Gmail ({} already read, skipped; query: {})",
                    emails.size(), alreadyRead, config.query());
            return emails;
        }
    }

    /** Downloads one message; on Gmail's rate limit (403/429) waits 2, 4, 8, 16 s and tries again. */
    private Message download(Gmail gmail, String id) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                Thread.sleep(PAUSE_MS);
                return gmail.users().messages().get(USER, id).setFormat("full").execute();
            } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
                boolean rateLimited = e.getStatusCode() == 429
                        || (e.getStatusCode() == 403 && e.getDetails() != null && e.getDetails().getErrors() != null
                        && e.getDetails().getErrors().stream().anyMatch(err -> err.getReason() != null
                        && err.getReason().toLowerCase().contains("ratelimit")));
                if (!rateLimited || attempt >= MAX_TRIES) {
                    throw e;
                }
                long waitMs = 1000L << attempt;   // 2, 4, 8, 16 s
                log.warn("Gmail rate limit reached, waiting {} s (attempt {}/{})", waitMs / 1000, attempt, MAX_TRIES);
                sleep(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }
    }

    private static void sleep(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    private Gmail client() throws IOException, GeneralSecurityException {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    NetHttpTransport transport = GoogleNetHttpTransport.newTrustedTransport();
                    client = new Gmail.Builder(transport, JSON, authorize(transport))
                            .setApplicationName("jobpilot")
                            .build();
                }
            }
        }
        return client;
    }

    private Credential authorize(NetHttpTransport transport) throws IOException {
        Path credentials = Path.of(config.credentialsFile());
        if (!Files.exists(credentials)) {
            throw new IllegalStateException("Gmail OAuth client not found at " + credentials
                    + ". See README > Gmail setup.");
        }
        try (Reader reader = Files.newBufferedReader(credentials)) {
            GoogleClientSecrets secrets = GoogleClientSecrets.load(JSON, reader);
            GoogleAuthorizationCodeFlow flow = new GoogleAuthorizationCodeFlow.Builder(
                    transport, JSON, secrets, List.of(GmailScopes.GMAIL_READONLY))
                    .setDataStoreFactory(new FileDataStoreFactory(Path.of(config.tokensDir()).toFile()))
                    .setAccessType("offline")
                    .build();
            LocalServerReceiver receiver = new LocalServerReceiver.Builder().setPort(8888).build();
            return new AuthorizationCodeInstalledApp(flow, receiver).authorize("user");
        }
    }

    static RawEmail toRawEmail(Message message) {
        String from = header(message, "From");
        String subject = header(message, "Subject");
        String html = findBody(message.getPayload(), "text/html");
        if (html == null) {
            String text = findBody(message.getPayload(), "text/plain");
            html = text == null ? "" : "<pre>" + text + "</pre>";
        }
        Instant received = message.getInternalDate() == null ? Instant.now() : Instant.ofEpochMilli(message.getInternalDate());
        return new RawEmail(message.getId(), from, subject, html, received);
    }

    private static String header(Message message, String name) {
        if (message.getPayload() == null || message.getPayload().getHeaders() == null) {
            return "";
        }
        return message.getPayload().getHeaders().stream()
                .filter(h -> name.equalsIgnoreCase(h.getName()))
                .map(MessagePartHeader::getValue)
                .findFirst().orElse("");
    }

    private static String findBody(MessagePart part, String mimeType) {
        if (part == null) {
            return null;
        }
        if (mimeType.equalsIgnoreCase(part.getMimeType()) && part.getBody() != null && part.getBody().getData() != null) {
            return new String(Base64.getUrlDecoder().decode(part.getBody().getData()), StandardCharsets.UTF_8);
        }
        if (part.getParts() != null) {
            for (MessagePart child : part.getParts()) {
                String found = findBody(child, mimeType);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
