package com.pair.domain.company.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.pair.global.security.CurrentUser;

/** 회사 회원 명단 CSV: 엑셀에서 저장한 그대로 올려도 읽혀야 한다 */
class CompanyRosterCsvTest {

    private static final String ROSTER = "회원명,회원이메일,역할\r\n김하늘,sky@example.com,MANAGER\r\n\"박, 서준\",park@example.com,proctor\r\n";

    @Test
    void 엑셀_기본_CSV_MS949도_읽는다() {
        var members = CompanyInquiryService.parseRoster(ROSTER.getBytes(Charset.forName("MS949")));
        assertThat(members).hasSize(2);
        assertThat(members.getFirst().name()).isEqualTo("김하늘");
        assertThat(members.get(1).name()).isEqualTo("박, 서준");
        assertThat(members.get(1).role()).isEqualTo(CurrentUser.Role.PROCTOR);
    }

    @Test
    void 엑셀이_끝에_붙이는_빈_칸_줄은_건너뛴다() {
        var members = CompanyInquiryService.parseRoster((ROSTER + ",,\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        assertThat(members).hasSize(2);
    }
}
