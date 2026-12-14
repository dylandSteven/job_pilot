package com.dyland.jobpilot.offer;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/offers")
public class RefilterController {

    private final RefilterService refilter;

    public RefilterController(RefilterService refilter) {
        this.refilter = refilter;
    }

    /** After editing rules.yaml: curl -X POST localhost:8080/api/offers/refilter */
    @PostMapping("/refilter")
    public RefilterService.RefilterReport refilter() {
        return refilter.refilter();
    }
}
