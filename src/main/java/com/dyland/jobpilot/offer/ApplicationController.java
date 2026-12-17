package com.dyland.jobpilot.offer;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Application status (replaces applied.txt).
 * <pre>
 * POST /api/offers/{id}/applied?ref=R0344270&amp;note=via Thales filler
 * POST /api/offers/{id}/status?value=INTERVIEW&amp;note=call on 12/01
 * GET  /api/offers/applied
 * </pre>
 */
@RestController
@RequestMapping("/api/offers")
public class ApplicationController {

    private final ApplicationService applications;

    public ApplicationController(ApplicationService applications) {
        this.applications = applications;
    }

    @PostMapping("/{id}/applied")
    public ApplicationDto applied(@PathVariable Long id, @RequestParam(required = false) String ref,
                                  @RequestParam(required = false) String note) {
        return ApplicationDto.of(applications.markApplied(id, ref, note));
    }

    @PostMapping("/{id}/status")
    public ApplicationDto status(@PathVariable Long id, @RequestParam ApplicationStatus value,
                                 @RequestParam(required = false) String note) {
        return ApplicationDto.of(applications.changeStatus(id, value, note));
    }

    @GetMapping("/applied")
    public List<ApplicationDto> applied() {
        return applications.applied().stream().map(ApplicationDto::of).toList();
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }

    public record ApplicationDto(Long id, String title, String company, String location, String url,
                                 ApplicationStatus status, Instant appliedAt, String ref, String note) {
        static ApplicationDto of(Offer o) {
            return new ApplicationDto(o.getId(), o.getTitle(), o.getCompany(), o.getLocation(), o.getUrl(),
                    o.getApplicationStatus(), o.getAppliedAt(), o.getApplicationRef(), o.getApplicationNote());
        }
    }
}
