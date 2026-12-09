package com.pair.domain.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pair.domain.company.dto.InquiryResponse;
import com.pair.domain.company.exception.CompanyInquiryStateException;
import com.pair.domain.company.service.CompanyInquiryService;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.domain.auth.AuthTestSupport;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 도입 문의 숨기기: 처리된 문의만 숨기고 되살릴 수 있다. 목록에는 숨김 여부가 함께 온다 */
class InquiryDismissIntegrationTest extends BearerIntegrationTest {

    @Autowired CompanyInquiryService inquiries;

    @Test
    void onlyHandledInquiriesCanBeDismissedAndRestored() {
        InquiryResponse pending = submit();
        assertThatThrownBy(() -> inquiries.dismiss(pending.id(), true)).isInstanceOf(CompanyInquiryStateException.class);
        assertThat(find(pending.id()).dismissed()).isFalse();

        inquiries.reject(pending.id(), 1L);
        inquiries.dismiss(pending.id(), true);
        assertThat(find(pending.id()).dismissed()).isTrue();

        inquiries.dismiss(pending.id(), false);
        assertThat(find(pending.id()).dismissed()).isFalse();
    }

    private InquiryResponse submit() {
        String s = UUID.randomUUID().toString().substring(0, 8);
        byte[] csv = ("﻿회원명,회원이메일,역할\r\n사용자,mgr-" + s + "@test.dev,MANAGER\r\n").getBytes(StandardCharsets.UTF_8);
        return inquiries.submit("숨김회사" + s, "사업자" + s, "담당자", "contact-" + s + "@test.dev", null,
                AuthTestSupport.LEGAL_VERSION, csv);
    }

    private InquiryResponse find(long id) {
        return inquiries.list().stream().filter(i -> i.id() == id).findFirst().orElseThrow();
    }
}
