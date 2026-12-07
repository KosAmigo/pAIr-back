package com.pair.domain.exam.controller;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.exam.dto.VisionServerRequestResponse;
import com.pair.domain.exam.dto.VisionServerNotifyResponse;
import com.pair.domain.exam.service.VisionReadyMailService;
import com.pair.domain.exam.service.VisionServerRequestService;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;

/** 관리자(ADMIN) 전용: 매니저가 회차를 만들며 쌓인 "추론 서버 켜 주세요" 요청 목록 */
@Tag(name = "관리자: 추론 서버 요청", description = "추론 서버 켜 달라는 요청 목록과 준비 완료 메일")
@RestController
@RequestMapping("/api/admin/vision-server/requests")
@RequiredArgsConstructor
public class AdminVisionServerRequestController {

    private final VisionServerRequestService requests;
    private final VisionReadyMailService notices;

    @Operation(summary = "추론 서버 켜 달라는 요청 목록 (관리자 전용)")
    @GetMapping
    public List<VisionServerRequestResponse> list(CurrentUser user) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        return requests.listForAdmin();
    }

    /** 회차 생성자에게 "추론 서버 준비됨" 메일을 보낸다. 서버가 준비됨일 때만, 이미 보냈어도 다시 보낸다 */
    @Operation(summary = "추론 서버 준비됨 메일 재발송 (관리자 전용)")
    @PostMapping("/{sessionId}/notify")
    public VisionServerNotifyResponse notify(CurrentUser user, @PathVariable Long sessionId) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        return new VisionServerNotifyResponse(sessionId, notices.resend(sessionId));
    }
}
