package com.pair.domain.announcement.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.announcement.dto.AnnouncementRequest;
import com.pair.domain.announcement.dto.AnnouncementResponse;
import com.pair.domain.announcement.entity.Announcement;
import com.pair.domain.announcement.exception.AnnouncementNotFoundException;
import com.pair.domain.announcement.repository.AnnouncementRepository;

@Service
@RequiredArgsConstructor
public class AnnouncementService {
    private final AnnouncementRepository announcements;
    private final Clock clock;

    /** 지금 보여 줄 공지. 로그인 없이 누구나 본다 */
    @Transactional(readOnly = true)
    public List<AnnouncementResponse> active() {
        Instant now = clock.instant();
        return announcements.findActive(now).stream().map(a -> AnnouncementResponse.from(a, now)).toList();
    }

    @Transactional(readOnly = true)
    public List<AnnouncementResponse> recent() {
        Instant now = clock.instant();
        return announcements.findTop20ByOrderByIdDesc().stream().map(a -> AnnouncementResponse.from(a, now)).toList();
    }

    @Transactional
    public AnnouncementResponse create(Long adminId, AnnouncementRequest request) {
        Instant now = clock.instant();
        Announcement saved = announcements.save(
                new Announcement(request.message().strip(), request.level(), adminId, request.endsAt(), now));
        return AnnouncementResponse.from(saved, now);
    }

    @Transactional
    public AnnouncementResponse close(Long id) {
        Instant now = clock.instant();
        Announcement a = announcements.findById(id).orElseThrow(() -> new AnnouncementNotFoundException(id));
        a.close(now);
        return AnnouncementResponse.from(a, now);
    }
}
