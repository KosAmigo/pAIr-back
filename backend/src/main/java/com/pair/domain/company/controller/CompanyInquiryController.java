package com.pair.domain.company.controller;

import com.pair.domain.company.dto.InquiryResponse;
import com.pair.domain.company.exception.MemberRosterException;
import com.pair.domain.company.service.CompanyInquiryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/company-inquiries")
@RequiredArgsConstructor
@Tag(name = "기업 문의", description = "기업 도입 문의 접수와 회원 명단 양식 내려받기")
public class CompanyInquiryController {

    static final String CSV_TEMPLATE = "\uFEFF회원명,회원이메일,역할\r\n홍길동,manager@example.com,MANAGER\r\n";

    private final CompanyInquiryService inquiries;

    @Operation(summary = "회원 명단 CSV 양식 다운로드")
    @GetMapping("/members-template.csv")
    public ResponseEntity<byte[]> memberTemplate() {
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename("company-members-template.csv", StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(CSV_TEMPLATE.getBytes(StandardCharsets.UTF_8));
    }

    /** 회원 명단 엑셀 양식(회차 대상자 양식과 같은 모양: 예시 행, 역할 목록, 작성 안내 시트) */
    @Operation(summary = "회원 명단 엑셀 양식 다운로드")
    @GetMapping("/members-template.xlsx")
    public ResponseEntity<byte[]> memberTemplateXlsx() {
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename("기업_회원명단_양식.xlsx", StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(com.pair.domain.company.service.CompanyMemberWorkbookService.template());
    }

    @Operation(summary = "기업 문의 접수(회원 명단 파일 포함)")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<InquiryResponse> submit(
            @RequestParam String companyName,
            @RequestParam String businessNo,
            @RequestParam String contactName,
            @RequestParam String contactEmail,
            @RequestParam(required = false) String message,
            @RequestParam(required = false) String privacyVersion,
            @RequestParam("members") MultipartFile membersFile) {
        CompanyInquiryService.requireRosterFile(membersFile);
        try {
            return ResponseEntity.status(201).body(inquiries.submit(companyName, businessNo, contactName, contactEmail,
                    message, privacyVersion, membersFile.getBytes()));
        } catch (java.io.IOException e) {
            throw new MemberRosterException("회원 명단 파일을 읽지 못했습니다.");
        }
    }
}
