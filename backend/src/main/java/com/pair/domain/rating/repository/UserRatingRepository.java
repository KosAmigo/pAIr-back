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

    /** 랭킹·티어 계산용: 일반 회원이면서 탈퇴하지 않은 사람의 MMR 과 닉네임·공개 여부 */
    @SuppressWarnings("unused") // 스프링 데이터가 구현하는 조회 결과 인터페이스
    interface RankRow {
        Long getUserId();
        double getMmr();
        int getRatedCount();
        int getSeasonId();
        int getSeasonRatedCount();
        String getNickname();
        boolean getRankingPublic();
    }

    @Query("""
            select u.userId as userId, u.mmr as mmr, u.ratedCount as ratedCount, u.seasonId as seasonId,
                   u.seasonRatedCount as seasonRatedCount, a.nickname as nickname, a.rankingPublic as rankingPublic
            from UserRating u, com.pair.domain.auth.entity.AuthAccount a
            where a.id = u.userId and a.role = com.pair.global.security.CurrentUser.Role.USER and a.memberStatus = 'ACTIVE'
            """)
    java.util.List<RankRow> findRankRows();
}
