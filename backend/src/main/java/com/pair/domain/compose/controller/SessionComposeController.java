package com.pair.domain.compose.controller;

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
@RestController
@RequestMapping("/api/console/session-compose")
@RequiredArgsConstructor
public class SessionComposeController {

    private final SessionComposeService compose;
    private final ConsoleAccessService access;

    @GetMapping("/options")
    public ComposeOptionsResponse options(CurrentUser user) {
        access.requireManager(user);
        return compose.options();
    }

    @PostMapping("/suggest")
    public ComposeSuggestResponse suggest(CurrentUser user, @Valid @RequestBody ComposeSuggestRequest req) {
        access.requireManager(user);
        return compose.suggest(req, user.companyId());
    }

    @PostMapping("/next")
    public ComposeNextResponse next(CurrentUser user, @Valid @RequestBody ComposeNextRequest req) {
        access.requireManager(user);
        return compose.next(req, user.companyId());
    }
}
