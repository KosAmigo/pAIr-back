package com.pair.domain.auth.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.pair.domain.auth.entity.UserConsent;

public interface UserConsentRepository extends JpaRepository<UserConsent, Long> {

    List<UserConsent> findByUserIdOrderByAgreedAtDesc(Long userId);
}
