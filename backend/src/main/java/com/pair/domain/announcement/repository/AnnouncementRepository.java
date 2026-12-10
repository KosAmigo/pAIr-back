package com.pair.domain.announcement.repository;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.announcement.entity.Announcement;

public interface AnnouncementRepository extends JpaRepository<Announcement, Long> {
    @Query("select a from Announcement a where a.closedAt is null and (a.endsAt is null or a.endsAt > :now) order by a.id desc")
    List<Announcement> findActive(@Param("now") Instant now);

    List<Announcement> findTop20ByOrderByIdDesc();
}
