package com.pair.domain.notification.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.pair.domain.notification.entity.PushSubscription;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {
    Optional<PushSubscription> findByEndpoint(String endpoint);

    List<PushSubscription> findByUserIdIn(Collection<Long> userIds);

    List<PushSubscription> findByUserIdOrderByIdAsc(Long userId);

    long deleteByEndpointAndUserId(String endpoint, Long userId);

    void deleteByEndpoint(String endpoint);
}
