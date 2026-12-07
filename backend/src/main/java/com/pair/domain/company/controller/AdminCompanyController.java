package com.pair.domain.company.controller;

import com.pair.domain.company.dto.CompanyDeletionResponse;
import com.pair.domain.company.dto.CompanyDetailResponse;
import com.pair.domain.company.dto.CompanyMemberResponse;
import com.pair.domain.company.dto.CompanyResponse;
import com.pair.domain.company.dto.InquiryResponse;
import com.pair.domain.company.dto.ManagerReplacementResponse;
import com.pair.domain.company.dto.ReplaceManagerRequest;
import com.pair.domain.company.service.CompanyDeletionService;
import com.pair.domain.company.service.CompanyInquiryService;
import com.pair.domain.company.service.CompanyMemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RestController;

import com.pair.global.security.CurrentUser;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/admin")
@Validated
@RequiredArgsConstructor
@Tag(name = "관리자 기업", description = "기업 문의 처리와 기업, 멤버 관리(관리자 전용)")
public class AdminCompanyController {

    private final CompanyInquiryService inquiries;
    private final CompanyMemberService members;
    private final CompanyDeletionService deletion;

    @Operation(summary = "기업 문의 목록 조회")
    @GetMapping("/company-inquiries")
    public List<InquiryResponse> inquiries(CurrentUser user) {
        user.requireAdmin();
        return inquiries.list();
    }

    @Operation(summary = "기업 문의 승인")
    @PostMapping("/company-inquiries/{inquiryId}/approve")
    public CompanyResponse approve(CurrentUser user, @PathVariable Long inquiryId) {
        user.requireAdmin();
        return inquiries.approve(inquiryId, user.userId());
    }

    @Operation(summary = "기업 문의 회원 명단 교체(파일 업로드)")
    @PostMapping(value = "/company-inquiries/{inquiryId}/members", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public InquiryResponse replaceMembers(CurrentUser user, @PathVariable Long inquiryId,
            @org.springframework.web.bind.annotation.RequestParam("file") MultipartFile file) throws java.io.IOException {
        user.requireAdmin();
        CompanyInquiryService.requireRosterFile(file);
        return inquiries.replaceRoster(inquiryId, file.getBytes());
    }

    /** 처리된 문의를 목록에서 숨긴다(모든 관리자). 대기 중 문의는 400 */
    @Operation(summary = "처리된 기업 문의 숨김")
    @PostMapping("/company-inquiries/{inquiryId}/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dismiss(CurrentUser user, @PathVariable Long inquiryId) {
        user.requireAdmin();
        inquiries.dismiss(inquiryId, true);
    }

    /** 숨긴 문의를 다시 보이게 한다 */
    @Operation(summary = "숨긴 기업 문의 복원")
    @PostMapping("/company-inquiries/{inquiryId}/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(CurrentUser user, @PathVariable Long inquiryId) {
        user.requireAdmin();
        inquiries.dismiss(inquiryId, false);
    }

    @Operation(summary = "기업 문의 거절")
    @PostMapping("/company-inquiries/{inquiryId}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reject(CurrentUser user, @PathVariable Long inquiryId) {
        user.requireAdmin();
        inquiries.reject(inquiryId, user.userId());
    }

    @Operation(summary = "기업 목록 조회")
    @GetMapping("/companies")
    public List<CompanyResponse> companies(CurrentUser user) {
        user.requireAdmin();
        return members.allCompanies();
    }

    @Operation(summary = "기업 상세 조회")
    @GetMapping("/companies/{companyId}")
    public CompanyDetailResponse company(CurrentUser user, @PathVariable Long companyId) {
        user.requireAdmin();
        return members.company(companyId);
    }

    /** 회사 삭제(소프트 삭제): 진행 중 회차가 있으면 409. 예정 회차 취소, 대기 초대 무효, 멤버 탈퇴 처리 */
    @Operation(summary = "기업 삭제(소프트 삭제, 진행 중 회차 있으면 409)")
    @DeleteMapping("/companies/{companyId}")
    public CompanyDeletionResponse delete(CurrentUser user, @PathVariable long companyId) {
        user.requireAdmin();
        return deletion.delete(companyId, user);
    }

    @Operation(summary = "기업 매니저 교체")
    @PostMapping("/companies/{companyId}/manager")
    public ManagerReplacementResponse replaceManager(CurrentUser user, @PathVariable long companyId,
            @Valid @RequestBody ReplaceManagerRequest request) {
        return members.replaceManager(companyId, user, request);
    }

    @Operation(summary = "멤버 온보딩 재발급")
    @PostMapping("/members/{userId}/onboarding/reissue")
    public CompanyMemberResponse reissueOnboarding(CurrentUser user, @PathVariable long userId) {
        return CompanyMemberResponse.from(members.reissue(userId, user));
    }
}
