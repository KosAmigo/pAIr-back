package com.pair.domain.rating.repository;

import com.pair.domain.rating.entity.UserRating;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRatingRepository extends JpaRepository<UserRating, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserRating u where u.userId = :userId")
    Optional<UserRating> lockById(@Param("userId") Long userId);
}
