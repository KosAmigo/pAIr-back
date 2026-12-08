package com.pair.domain.company.controller;

import com.pair.domain.auth.service.RefreshCookieService;
import com.pair.domain.company.dto.InviteAcceptRequest;
import com.pair.domain.company.dto.InviteInfoResponse;
import com.pair.domain.company.service.CompanyInviteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/company-invites")
@Validated
@RequiredArgsConstructor
@Tag(name = "기업 초대", description = "초대 토큰으로 정보 확인, 이메일 인증, 가입 수락")
public class CompanyInviteController {

    private final CompanyInviteService invites;

    @Operation(summary = "초대 정보 확인")
    @GetMapping("/{token}")
    public ResponseEntity<InviteInfoResponse> inspect(@PathVariable String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(invites.inspect(token));
    }

    @Operation(summary = "가입 인증 코드 이메일 발송")
    @PostMapping("/{token}/email-verifications")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestVerification(@PathVariable String token) {
        invites.requestSignupCode(token);
    }

    @Operation(summary = "초대 수락 및 가입")
    @PostMapping("/accept")
    public ResponseEntity<com.pair.domain.auth.dto.AuthResponse> accept(@Valid @RequestBody InviteAcceptRequest request) {
        return RefreshCookieService.issue(HttpStatus.CREATED, invites.accept(request));
    }
}
