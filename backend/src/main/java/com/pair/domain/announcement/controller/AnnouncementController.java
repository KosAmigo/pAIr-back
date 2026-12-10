package com.pair.domain.announcement.controller;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.announcement.dto.AnnouncementResponse;
import com.pair.domain.announcement.service.AnnouncementService;

@Tag(name = "서비스 공지", description = "화면 위에 띄우는 장애·점검 공지 조회 (로그인 불필요)")
@RestController
@RequestMapping("/api/announcements")
@RequiredArgsConstructor
public class AnnouncementController {
    private final AnnouncementService announcements;

    @Operation(summary = "지금 보여 줄 공지 목록")
    @GetMapping
    public List<AnnouncementResponse> active() {
        return announcements.active();
    }
}
