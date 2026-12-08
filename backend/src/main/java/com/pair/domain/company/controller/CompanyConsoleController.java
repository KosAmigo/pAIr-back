package com.pair.domain.company.controller;

import com.pair.domain.company.dto.CompanyInviteRequest;
import com.pair.domain.company.dto.DelegateRequest;
import com.pair.domain.company.dto.InviteSentResponse;
import com.pair.domain.company.dto.MemberListResponse;
import com.pair.domain.company.service.CompanyInviteService;
import com.pair.domain.company.service.CompanyMemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.pair.global.security.CurrentUser;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/console/company")
@Validated
@RequiredArgsConstructor
@Tag(name = "기업 콘솔", description = "기업 매니저의 멤버 조회, 감독관 초대, 매니저 위임")
public class CompanyConsoleController {

    private final CompanyMemberService members;
    private final CompanyInviteService invites;

    @Operation(summary = "기업 멤버 목록 조회")
    @GetMapping("/members")
    public MemberListResponse members(CurrentUser user) {
        return members.membersForManager(user);
    }

    @Operation(summary = "감독관 초대 이메일 발송")
    @PostMapping("/proctor-invites")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public InviteSentResponse inviteProctor(CurrentUser user, @Valid @RequestBody CompanyInviteRequest request) {
        invites.inviteProctor(user, request.email());
        return new InviteSentResponse("감독관 초대 이메일을 발송했습니다.");
    }

    @Operation(summary = "매니저 권한 위임")
    @PostMapping("/manager-delegation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delegate(CurrentUser user, @Valid @RequestBody DelegateRequest request) {
        members.delegate(user, request.proctorUserId());
    }
}
