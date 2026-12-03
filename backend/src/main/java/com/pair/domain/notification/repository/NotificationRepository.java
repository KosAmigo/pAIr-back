package com.pair.domain.notification.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.notification.entity.Notification;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    @Query("select n from Notification n where n.userId = :userId order by n.createdAt desc, n.id desc")
    List<Notification> findRecent(@Param("userId") Long userId, Pageable page);

    long countByUserIdAndReadAtIsNull(Long userId);

    Optional<Notification> findByIdAndUserId(Long id, Long userId);

    /** 이미 알림을 받은 사용자 (같은 dedupeKey) */
    @Query("select n.userId from Notification n where n.dedupeKey = :dedupeKey and n.userId in :userIds")
    List<Long> findUserIdsWithDedupeKey(@Param("dedupeKey") String dedupeKey, @Param("userIds") Collection<Long> userIds);

    /** 안 읽은 알림만 읽음으로. 처리한 건수 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Notification n set n.readAt = :now where n.userId = :userId and n.readAt is null")
    int markAllRead(@Param("userId") Long userId, @Param("now") Instant now);
}
