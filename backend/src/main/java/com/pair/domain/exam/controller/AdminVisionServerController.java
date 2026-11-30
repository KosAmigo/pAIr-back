package com.pair.domain.exam.controller;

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
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;

/** 관리자(ADMIN) 전용: 추론 서버(RunPod Pod)의 상태를 보고 켜고 끈다. 기업 담당자·감독관은 403 */
@RestController
@RequestMapping("/api/admin/vision-server")
public class AdminVisionServerController {

    private final VisionServerService server;

    public AdminVisionServerController(VisionServerService server) {
        this.server = server;
    }

    @GetMapping
    public VisionServerStatusResponse status(CurrentUser user) {
        requireAdmin(user);
        return server.status();
    }

    @PostMapping("/start")
    public ResponseEntity<VisionServerStatusResponse> start(CurrentUser user) {
        requireAdmin(user);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(server.start());
    }

    @PostMapping("/stop")
    public ResponseEntity<VisionServerStatusResponse> stop(CurrentUser user, @RequestParam(defaultValue = "false") boolean force) {
        requireAdmin(user);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(server.stop(force));
    }

    /** 시험 중인 응시자가 있어 끄지 못함: { code: "ACTIVE_PARTICIPANTS", activeParticipants } */
    @ExceptionHandler(VisionServerBusyException.class)
    ResponseEntity<VisionServerBusyResponse> busy(VisionServerBusyException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(VisionServerBusyResponse.of(e.activeParticipants()));
    }

    private static void requireAdmin(CurrentUser user) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
    }
}
