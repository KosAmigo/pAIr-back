package com.pair.domain.rating.repository;

import com.pair.domain.rating.entity.SeasonResult;
import com.pair.domain.rating.entity.SeasonResultKey;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SeasonResultRepository extends JpaRepository<SeasonResult, SeasonResultKey> {

    @Query("select count(r) > 0 from SeasonResult r where r.id.seasonId = :season")
    boolean existsBySeason(@Param("season") int season);

    @Query("select r from SeasonResult r where r.id.seasonId = :season")
    List<SeasonResult> findBySeason(@Param("season") int season);

    /** 시즌별 참여자 수(지난 시즌 목록) */
    @SuppressWarnings("unused") // 스프링 데이터가 구현하는 조회 결과 인터페이스
    interface SeasonCount {
        int getSeasonId();
        long getParticipants();
    }

    @Query("select r.id.seasonId as seasonId, count(r) as participants from SeasonResult r group by r.id.seasonId order by r.id.seasonId desc")
    List<SeasonCount> countBySeason();

    @Modifying
    @Query("delete from SeasonResult r where r.id.seasonId = :season")
    void deleteBySeason(@Param("season") int season);

    @Modifying
    @Query("delete from SeasonResult r")
    void deleteAllResults();
}
