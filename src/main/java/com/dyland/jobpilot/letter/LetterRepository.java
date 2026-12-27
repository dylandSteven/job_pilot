package com.dyland.jobpilot.letter;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface LetterRepository extends JpaRepository<Letter, Long> {

    boolean existsByOfferId(Long offerId);

    @Query("select l from Letter l join fetch l.offer order by l.createdAt desc")
    List<Letter> findAllWithOffer();

    @Query("select l from Letter l join fetch l.offer where l.status = :status order by l.createdAt desc")
    List<Letter> findByStatusWithOffer(@Param("status") LetterStatus status);

    @Query("select l from Letter l join fetch l.offer where l.offer.id = :offerId order by l.createdAt desc")
    List<Letter> findByOfferIdWithOffer(@Param("offerId") Long offerId);

    @Query("select l from Letter l join fetch l.offer where l.id = :id")
    Optional<Letter> findByIdWithOffer(@Param("id") Long id);
}
