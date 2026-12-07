package com.pair.domain.compose.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.compose.dto.ComposeNextRequest;
import com.pair.domain.compose.dto.ComposeNextResponse;
import com.pair.domain.compose.dto.ComposeOptionsResponse;
import com.pair.domain.compose.dto.ComposeSuggestRequest;
import com.pair.domain.compose.dto.ComposeSuggestResponse;
import com.pair.domain.compose.service.SessionComposeService;
import com.pair.domain.exam.service.ConsoleAccessService;
import com.pair.global.security.CurrentUser;

/** 회차 빠른 구성 API. 회차를 고치는 사람(MANAGER, ADMIN)만 쓴다. 노출 수는 로그인한 회사 기준이라 다른 회사 회차 내용은 나가지 않는다 */
@Tag(name = "회차 빠른 구성", description = "회차 구성 옵션과 과제 추천 (매니저, 관리자)")
@RestController
@RequestMapping("/api/console/session-compose")
@RequiredArgsConstructor
public class SessionComposeController {

    private final SessionComposeService compose;
    private final ConsoleAccessService access;

    @Operation(summary = "회차 구성 옵션 조회")
    @GetMapping("/options")
    public ComposeOptionsResponse options(CurrentUser user) {
        access.requireManager(user);
        return compose.options();
    }

    @Operation(summary = "회차 구성 과제 추천")
    @PostMapping("/suggest")
    public ComposeSuggestResponse suggest(CurrentUser user, @Valid @RequestBody ComposeSuggestRequest req) {
        access.requireManager(user);
        return compose.suggest(req, user.companyId());
    }

    @Operation(summary = "회차 구성 다음 후보 받기")
    @PostMapping("/next")
    public ComposeNextResponse next(CurrentUser user, @Valid @RequestBody ComposeNextRequest req) {
        access.requireManager(user);
        return compose.next(req, user.companyId());
    }
}
