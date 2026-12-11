package com.dyland.jobpilot.verdict;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface VerdictRepository extends JpaRepository<Verdict, Long> {

    // "join fetch" loads the offer in the same query. Without it, reading verdict.getOffer()
    // after the query would fail (LAZY relation + open-in-view: false).
    @Query("select v from Verdict v join fetch v.offer order by v.fitScore desc, v.createdAt desc")
    List<Verdict> findAllWithOffer();

    @Query("select v from Verdict v join fetch v.offer where v.decision = :decision "
            + "order by v.fitScore desc, v.createdAt desc")
    List<Verdict> findByDecisionWithOffer(@Param("decision") Decision decision);
}
