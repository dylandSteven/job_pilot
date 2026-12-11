package com.dyland.jobpilot.offer;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface OfferRepository extends JpaRepository<Offer, Long> {

    boolean existsByDedupKey(String dedupKey);

    List<Offer> findByFilterPassedAndFetchedAtAfterOrderByFetchedAtDesc(boolean filterPassed, Instant after);

    List<Offer> findByFetchedAtAfterOrderByFetchedAtDesc(Instant after);
}
