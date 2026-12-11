package com.dyland.jobpilot.ingest;

import com.dyland.jobpilot.config.JobPilotProperties;
import com.dyland.jobpilot.filter.FilterResult;
import com.dyland.jobpilot.filter.RuleFilter;
import com.dyland.jobpilot.ingest.parser.AlertParser;
import com.dyland.jobpilot.offer.Offer;
import com.dyland.jobpilot.offer.OfferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Stages 1-2: read alert emails, parse offers, dedup, apply the rule filter, store. */
@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final List<MailSource> mailSources;
    private final List<AlertParser> parsers;
    private final RuleFilter ruleFilter;
    private final OfferRepository offers;
    private final ProcessedEmailRepository processedEmails;
    private final JobPilotProperties properties;
    private final Clock clock;

    public IngestionService(List<MailSource> mailSources, List<AlertParser> parsers, RuleFilter ruleFilter,
                            OfferRepository offers, ProcessedEmailRepository processedEmails,
                            JobPilotProperties properties, Optional<Clock> clock) {
        this.mailSources = mailSources;
        this.parsers = parsers;
        this.ruleFilter = ruleFilter;
        this.offers = offers;
        this.processedEmails = processedEmails;
        this.properties = properties;
        this.clock = clock.orElse(Clock.systemUTC());
    }

    @Transactional
    public IngestionReport run() {
        if (mailSources.isEmpty()) {
            log.warn("No mail source configured. Set jobpilot.gmail.enabled=true (see README).");
        }
        int read = 0, skipped = 0, unparsed = 0, parsed = 0, duplicates = 0, stored = 0, passed = 0;
        Set<String> seenThisRun = new HashSet<>();

        for (MailSource source : mailSources) {
            for (RawEmail email : source.fetchAlerts()) {
                read++;
                if (email.messageId() != null && processedEmails.existsById(email.messageId())) {
                    skipped++;
                    continue;
                }
                dump(email);

                Optional<AlertParser> parser = parsers.stream().filter(p -> p.supports(email)).findFirst();
                List<ParsedOffer> found = parser.map(p -> p.parse(email)).orElse(List.of());
                if (found.isEmpty()) {
                    unparsed++;
                    log.warn("No offers extracted from email '{}' from {} (parser: {})", email.subject(), email.from(),
                            parser.map(p -> p.source().name()).orElse("none"));
                }

                for (ParsedOffer p : found) {
                    parsed++;
                    String key = DedupKeys.of(p);
                    if (!seenThisRun.add(key) || offers.existsByDedupKey(key)) {
                        duplicates++;
                        continue;
                    }
                    FilterResult verdict = ruleFilter.evaluate(p);
                    offers.save(new Offer(p.source(), p.url(), p.title(), p.company(), p.location(), p.contract(),
                            p.rawText(), Instant.now(clock), key, email.messageId(), verdict.passed(),
                            verdict.reasonsAsText()));
                    stored++;
                    if (verdict.passed()) {
                        passed++;
                    }
                }

                if (email.messageId() != null && !found.isEmpty()) {
                    processedEmails.save(new ProcessedEmail(email.messageId(),
                            parser.map(p -> p.source().name()).orElse(null), Instant.now(clock), found.size()));
                }
            }
        }

        IngestionReport report = new IngestionReport(read, skipped, unparsed, parsed, duplicates, stored, passed);
        log.info("Ingestion finished: {}", report);
        return report;
    }

    private void dump(RawEmail email) {
        String dir = properties.gmail() == null ? null : properties.gmail().dumpDir();
        if (dir == null || dir.isBlank() || email.html() == null) {
            return;
        }
        try {
            Path folder = Files.createDirectories(Path.of(dir));
            String name = (email.messageId() == null ? String.valueOf(email.hashCode()) : email.messageId()) + ".html";
            String header = "<!-- from: " + email.from() + " | subject: " + email.subject() + " -->\n";
            Files.writeString(folder.resolve(name), header + email.html(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("Could not dump email {}: {}", email.messageId(), e.getMessage());
        }
    }
}
