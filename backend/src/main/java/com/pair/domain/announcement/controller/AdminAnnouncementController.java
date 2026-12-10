package com.pair.domain.announcement.controller;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.announcement.dto.AnnouncementRequest;
import com.pair.domain.announcement.dto.AnnouncementResponse;
import com.pair.domain.announcement.service.AnnouncementService;
import com.pair.global.security.CurrentUser;

@Tag(name = "서비스 공지 관리", description = "장애·점검 공지 올리기와 내리기 (관리자 전용)")
@RestController
@RequestMapping("/api/admin/announcements")
@RequiredArgsConstructor
public class AdminAnnouncementController {
    private final AnnouncementService announcements;

    @Operation(summary = "최근 공지 목록 (내린 것 포함)")
    @GetMapping
    public List<AnnouncementResponse> recent(CurrentUser user) {
        user.requireAdmin();
        return announcements.recent();
    }

    @Operation(summary = "공지 올리기")
    @PostMapping
    public AnnouncementResponse create(CurrentUser user, @Valid @RequestBody AnnouncementRequest request) {
        user.requireAdmin();
        return announcements.create(user.userId(), request);
    }

    @Operation(summary = "공지 내리기")
    @PostMapping("/{id}/close")
    public AnnouncementResponse close(CurrentUser user, @PathVariable Long id) {
        user.requireAdmin();
        return announcements.close(id);
    }
}
