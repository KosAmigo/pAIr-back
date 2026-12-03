package com.pair.domain.exam.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.exam.entity.EnvCheckPhoto;

public interface EnvCheckPhotoRepository extends JpaRepository<EnvCheckPhoto, Long> {

    List<EnvCheckPhoto> findByParticipantIdOrderByIdAsc(Long participantId);

    Optional<EnvCheckPhoto> findByParticipantIdAndStage(Long participantId, EnvCheckPhoto.Stage stage);

    /** 회차가 endedBefore 이전에 끝났고 아직 파일을 지우지 않은 점검 사진이 있는 회차 번호 (삭제 후보) */
    @Query("""
            select distinct p.session.id from EnvCheckPhoto f, ExamParticipant p
            where p.id = f.participantId and p.session.endsAt < :endedBefore
              and f.storageKey is not null and f.deletedAt is null
            """)
    List<Long> findSessionIdsWithLive(@Param("endedBefore") Instant endedBefore);

    /** 한 회차에서 아직 파일을 지우지 않은 점검 사진 */
    @Query("""
            select f from EnvCheckPhoto f, ExamParticipant p
            where p.id = f.participantId and p.session.id = :sessionId
              and f.storageKey is not null and f.deletedAt is null
            order by f.id
            """)
    List<EnvCheckPhoto> findLiveOfSession(@Param("sessionId") Long sessionId, Pageable page);
}
