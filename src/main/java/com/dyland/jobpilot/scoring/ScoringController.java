package com.dyland.jobpilot.scoring;

import com.dyland.jobpilot.offer.Offer;
import com.dyland.jobpilot.verdict.Decision;
import com.dyland.jobpilot.verdict.Verdict;
import com.dyland.jobpilot.verdict.VerdictRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api")
public class ScoringController {

    private final ScoringService scoring;
    private final VerdictRepository verdicts;

    public ScoringController(ScoringService scoring, VerdictRepository verdicts) {
        this.scoring = scoring;
        this.verdicts = verdicts;
    }

    /** Scores up to {@code limit} unscored offers. Takes a few seconds per offer. */
    @PostMapping("/score/run")
    public ScoringReport run(@RequestParam(defaultValue = "50") int limit) {
        return scoring.run(limit);
    }

    /** The review list: best scores first. Optional filter: ?decision=APPLY */
    @GetMapping("/verdicts")
    public List<VerdictDto> list(@RequestParam(required = false) Decision decision) {
        List<Verdict> result = decision == null
                ? verdicts.findAllWithOffer()
                : verdicts.findByDecisionWithOffer(decision);
        return result.stream().map(VerdictDto::from).toList();
    }

    public record VerdictDto(Long offerId, String title, String company, String location, String url,
                             int fitScore, Decision decision, String reason, String model,
                             Long durationMs, Instant scoredAt) {
        static VerdictDto from(Verdict v) {
            Offer o = v.getOffer();
            return new VerdictDto(o.getId(), o.getTitle(), o.getCompany(), o.getLocation(), o.getUrl(),
                    v.getFitScore(), v.getDecision(), v.getReasons(), v.getModelUsed(),
                    v.getDurationMs(), v.getCreatedAt());
        }
    }
}
