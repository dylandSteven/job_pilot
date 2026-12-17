package com.dyland.jobpilot.offer;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;

public interface OfferRepository extends JpaRepository<Offer, Long> {

    boolean existsByDedupKey(String dedupKey);

    List<Offer> findByFilterPassedAndFetchedAtAfterOrderByFetchedAtDesc(boolean filterPassed, Instant after);

    List<Offer> findByFetchedAtAfterOrderByFetchedAtDesc(Instant after);

    /** Offers that passed the rule filter and have no verdict yet: the scoring queue. */
    @Query("select o from Offer o where o.filterPassed = true "
            + "and o.applicationStatus = com.dyland.jobpilot.offer.ApplicationStatus.NEW "
            + "and not exists (select v from Verdict v where v.offer = o) "
            + "order by o.fetchedAt desc")
    List<Offer> findUnscored();

    List<Offer> findByApplicationStatusNotOrderByAppliedAtDesc(ApplicationStatus status);

    List<Offer> findByApplicationStatusNotAndCompanyIgnoreCase(ApplicationStatus status, String company);
}
