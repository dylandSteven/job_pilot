package com.dyland.jobpilot.web;

import com.dyland.jobpilot.ingest.IngestionReport;
import com.dyland.jobpilot.ingest.IngestionService;
import com.dyland.jobpilot.ingest.OfferSource;
import com.dyland.jobpilot.offer.ContractType;
import com.dyland.jobpilot.offer.Offer;
import com.dyland.jobpilot.offer.OfferRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api")
public class OfferController {

    private final OfferRepository offers;
    private final IngestionService ingestionService;

    public OfferController(OfferRepository offers, IngestionService ingestionService) {
        this.offers = offers;
        this.ingestionService = ingestionService;
    }

    /** The daily candidate list: offers that passed the rule filter in the last {@code days} days. */
    @GetMapping("/offers")
    public List<OfferDto> list(@RequestParam(defaultValue = "1") int days,
                               @RequestParam(defaultValue = "true") boolean passedOnly) {
        Instant since = Instant.now().minus(Duration.ofDays(days));
        List<Offer> result = passedOnly
                ? offers.findByFilterPassedAndFetchedAtAfterOrderByFetchedAtDesc(true, since)
                : offers.findByFetchedAtAfterOrderByFetchedAtDesc(since);
        return result.stream().map(OfferDto::from).toList();
    }

    @PostMapping("/ingest/run")
    public IngestionReport runIngestion() {
        return ingestionService.run();
    }

    public record OfferDto(Long id, OfferSource source, String title, String company, String location,
                           ContractType contract, String url, Instant fetchedAt, boolean filterPassed,
                           String filterReasons) {
        static OfferDto from(Offer o) {
            return new OfferDto(o.getId(), o.getSource(), o.getTitle(), o.getCompany(), o.getLocation(),
                    o.getContract(), o.getUrl(), o.getFetchedAt(), o.isFilterPassed(), o.getFilterReasons());
        }
    }
}
