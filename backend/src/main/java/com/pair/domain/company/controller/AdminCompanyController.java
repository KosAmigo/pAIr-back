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
import java.util.List;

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
public class AdminCompanyController {

    private final CompanyInquiryService inquiries;
    private final CompanyMemberService members;
    private final CompanyDeletionService deletion;

    public AdminCompanyController(CompanyInquiryService inquiries, CompanyMemberService members,
            CompanyDeletionService deletion) {
        this.inquiries = inquiries;
        this.members = members;
        this.deletion = deletion;
    }

    @GetMapping("/company-inquiries")
    public List<InquiryResponse> inquiries(CurrentUser user) {
        requireAdmin(user);
        return inquiries.list();
    }

    @PostMapping("/company-inquiries/{inquiryId}/approve")
    public CompanyResponse approve(CurrentUser user, @PathVariable Long inquiryId) {
        requireAdmin(user);
        return inquiries.approve(inquiryId, user.userId());
    }

    @PostMapping(value = "/company-inquiries/{inquiryId}/members", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public InquiryResponse replaceMembers(CurrentUser user, @PathVariable Long inquiryId,
            @org.springframework.web.bind.annotation.RequestParam("file") MultipartFile file) throws java.io.IOException {
        requireAdmin(user);
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("회원 명단 파일(엑셀 또는 CSV)을 올려 주세요.");
        String filename = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (!filename.endsWith(".csv") && !filename.endsWith(".xlsx")) throw new IllegalArgumentException("회원 명단은 엑셀(.xlsx) 또는 CSV 파일만 올릴 수 있습니다.");
        return inquiries.replaceRoster(inquiryId, file.getBytes());
    }

    /** 처리된 문의를 목록에서 숨긴다(모든 관리자). 대기 중 문의는 400 */
    @PostMapping("/company-inquiries/{inquiryId}/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dismiss(CurrentUser user, @PathVariable Long inquiryId) {
        requireAdmin(user);
        inquiries.dismiss(inquiryId, true);
    }

    /** 숨긴 문의를 다시 보이게 한다 */
    @PostMapping("/company-inquiries/{inquiryId}/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(CurrentUser user, @PathVariable Long inquiryId) {
        requireAdmin(user);
        inquiries.dismiss(inquiryId, false);
    }

    @PostMapping("/company-inquiries/{inquiryId}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reject(CurrentUser user, @PathVariable Long inquiryId) {
        requireAdmin(user);
        inquiries.reject(inquiryId, user.userId());
    }

    @GetMapping("/companies")
    public List<CompanyResponse> companies(CurrentUser user) {
        requireAdmin(user);
        return members.allCompanies();
    }

    @GetMapping("/companies/{companyId}")
    public CompanyDetailResponse company(CurrentUser user, @PathVariable Long companyId) {
        requireAdmin(user);
        return members.company(companyId);
    }

    /** 회사 삭제(소프트 삭제): 진행 중 회차가 있으면 409. 예정 회차 취소, 대기 초대 무효, 멤버 탈퇴 처리 */
    @DeleteMapping("/companies/{companyId}")
    public CompanyDeletionResponse delete(CurrentUser user, @PathVariable long companyId) {
        requireAdmin(user);
        return deletion.delete(companyId, user);
    }

    @PostMapping("/companies/{companyId}/manager")
    public ManagerReplacementResponse replaceManager(CurrentUser user, @PathVariable long companyId,
            @Valid @RequestBody ReplaceManagerRequest request) {
        return members.replaceManager(companyId, user, request);
    }

    @PostMapping("/members/{userId}/onboarding/reissue")
    public CompanyMemberResponse reissueOnboarding(CurrentUser user, @PathVariable long userId) {
        return CompanyMemberResponse.from(members.reissue(userId, user));
    }

    private static void requireAdmin(CurrentUser user) {
        if (!user.isAdmin()) throw new com.pair.global.error.ForbiddenException("관리자 권한이 필요합니다.");
    }
}
