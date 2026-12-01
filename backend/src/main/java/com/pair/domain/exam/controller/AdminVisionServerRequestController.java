package com.pair.domain.exam.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.exam.dto.VisionServerRequestResponse;
import com.pair.domain.exam.service.VisionServerRequestService;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;

/** 관리자(ADMIN) 전용: 매니저가 회차를 만들며 쌓인 "추론 서버 켜 주세요" 요청 목록 */
@RestController
@RequestMapping("/api/admin/vision-server/requests")
public class AdminVisionServerRequestController {

    private final VisionServerRequestService requests;

    public AdminVisionServerRequestController(VisionServerRequestService requests) {
        this.requests = requests;
    }

    @GetMapping
    public List<VisionServerRequestResponse> list(CurrentUser user) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        return requests.listForAdmin();
    }
}
