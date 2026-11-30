package com.pair.domain.rating.repository;

import com.pair.domain.rating.entity.TierCutoff;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TierCutoffRepository extends JpaRepository<TierCutoff, Long> {

    Optional<TierCutoff> findFirstBySeasonIdOrderByComputedAtDesc(int seasonId);
}
