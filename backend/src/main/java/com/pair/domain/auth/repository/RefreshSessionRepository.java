package com.pair.domain.auth.repository;

import com.pair.domain.auth.entity.RefreshSession;
import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshSessionRepository extends JpaRepository<RefreshSession, String> {
    /** 액세스 토큰이 가리키는 로그인 세션이 아직 살아 있는지(폐기되지 않고 만료 전인지) */
    boolean existsBySessionIdAndUserIdAndExpiresAtAfter(String sessionId, Long userId, Instant now);

    @Modifying
    @Query("""
            update RefreshSession s set s.tokenHash = :newHash, s.expiresAt = :newExpiry
            where s.sessionId = :id and s.userId = :userId and s.tokenHash = :oldHash and s.expiresAt > :now
            """)
    int rotate(@Param("id") String id, @Param("userId") long userId, @Param("oldHash") String oldHash,
            @Param("newHash") String newHash, @Param("now") Instant now, @Param("newExpiry") Instant newExpiry);

    @Modifying
    @Query("""
            delete from RefreshSession s where s.sessionId = :id and s.userId = :userId
            and s.tokenHash = :hash and s.expiresAt > :now
            """)
    int revoke(@Param("id") String id, @Param("userId") long userId, @Param("hash") String hash,
            @Param("now") Instant now);

    @Modifying
    @Query("delete from RefreshSession s where s.userId = :userId")
    void revokeAll(@Param("userId") long userId);

    @Modifying
    @Query("delete from RefreshSession s where s.expiresAt <= :now")
    void deleteExpired(@Param("now") Instant now);
}
