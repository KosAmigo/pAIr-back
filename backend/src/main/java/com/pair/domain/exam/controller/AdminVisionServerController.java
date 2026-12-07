package com.pair.domain.exam.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.exam.dto.VisionServerBusyResponse;
import com.pair.domain.exam.dto.VisionServerStatusResponse;
import com.pair.domain.exam.exception.VisionServerBusyException;
import com.pair.domain.exam.service.VisionServerService;
import com.pair.global.security.CurrentUser;

/** 관리자(ADMIN) 전용: 추론 서버(RunPod Pod)의 상태를 보고 켜고 끈다. 기업 담당자·감독관은 403 */
@Tag(name = "관리자: 추론 서버", description = "추론 서버(RunPod Pod) 상태 조회와 켜기, 끄기")
@RestController
@RequestMapping("/api/admin/vision-server")
@RequiredArgsConstructor
public class AdminVisionServerController {

    private final VisionServerService server;

    @Operation(summary = "추론 서버 상태 조회 (관리자 전용)")
    @GetMapping
    public VisionServerStatusResponse status(CurrentUser user) {
        user.requireAdmin();
        return server.status();
    }

    @Operation(summary = "추론 서버 켜기 (관리자 전용)")
    @PostMapping("/start")
    public ResponseEntity<VisionServerStatusResponse> start(CurrentUser user) {
        user.requireAdmin();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(server.start());
    }

    @Operation(summary = "추론 서버 끄기 (응시자 있으면 409)")
    @PostMapping("/stop")
    public ResponseEntity<VisionServerStatusResponse> stop(CurrentUser user, @RequestParam(defaultValue = "false") boolean force) {
        user.requireAdmin();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(server.stop(force));
    }

    /** 시험 중인 응시자가 있어 끄지 못함: { code: "ACTIVE_PARTICIPANTS", activeParticipants } */
    @ExceptionHandler(VisionServerBusyException.class)
    ResponseEntity<VisionServerBusyResponse> busy(VisionServerBusyException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(VisionServerBusyResponse.of(e.activeParticipants()));
    }
}
