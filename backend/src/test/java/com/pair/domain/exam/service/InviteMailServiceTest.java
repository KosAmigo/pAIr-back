package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.HtmlUtils;

import com.pair.domain.exam.dto.SessionNoticeDto;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.global.config.ExamProperties;

/** 초대·변경·하루 전 메일의 입장 안내(시작 30분 전 입장, 감독 종류별 문구)가 글자·HTML 양쪽에 들어가는지 본다 */
class InviteMailServiceTest {
    /** 2026-12-10 10:00 KST 시작 → 입장 가능 09:30 */
    private static final Instant STARTS = Instant.parse("2026-12-10T01:00:00Z");
    private static final Instant ENDS = Instant.parse("2026-12-10T03:00:00Z");
    private static final String ENTRY_OPENS = "2026-12-10 09:30 (한국 시간)";

    private final InviteMailService service = new InviteMailService(null, null, null, ExamProperties.defaults());

    private static ExamParticipant participant(boolean proctoring, boolean serverVision) {
        ExamSession s = new ExamSession(1L, "백엔드 실전", STARTS, ENDS, proctoring, List.of(1L), 1L, STARTS.minusSeconds(86_400));
        s.changeServerVision(serverVision);
        return new ExamParticipant(s, "a@pair.test", "김응시", "hash", STARTS.minusSeconds(86_400));
    }

    /** HTML 은 · 같은 글자를 엔티티(&middot;)로 쓰므로 풀어서 비교한다 */
    private static String html(InviteMailService.Mail mail) {
        return HtmlUtils.htmlUnescape(mail.html());
    }

    private static void assertBoth(InviteMailService.Mail mail, String... expected) {
        for (String part : expected) {
            assertThat(mail.text()).as("text").contains(part);
            assertThat(html(mail)).as("html").contains(part);
        }
    }

    @Test
    @DisplayName("서버 추론 감독 회차 초대 메일: 30분 전 입장 시각과 웹캠·휴대폰·환경 점검 안내가 text 와 html 에 모두 있다")
    void invite_serverVision_hasFullGuide() {
        InviteMailService.Mail mail = service.invite(participant(true, true), "tok");

        assertBoth(mail, ENTRY_OPENS, "시험 시작 30분 전까지 입장해 주세요", "감독 동의, 웹캠과 휴대폰 보조 캠 연결, 응시 환경 점검(귀·손목 사진, 책상)",
                "준비물: 웹캠이 있는 PC(크롬 권장), 카메라가 있는 휴대폰, 휴대폰 거치대.", "QR 코드");
        assertThat(mail.text()).contains("입장 가능 시각: " + ENTRY_OPENS).contains("2026-12-10 10:00 ~ 2026-12-10 12:00");
        assertThat(html(mail)).contains("입장 가능 시각 (시작 30분 전)");
        assertThat(mail.text()).doesNotContain("카메라 점검을 마쳐");
    }

    @Test
    @DisplayName("서버 추론을 끈 감독 회차: 카메라·휴대폰 준비물 없이 전체 화면·이탈 안내만 한다")
    void invite_browserOnlyProctoring_hasNoCameraGuide() {
        InviteMailService.Mail mail = service.invite(participant(true, false), "tok");

        assertBoth(mail, ENTRY_OPENS, "시험 시작 30분 전까지 입장해 주세요", "전체 화면을 유지", "이탈로 기록");
        assertThat(mail.text()).doesNotContain("휴대폰").doesNotContain("웹캠");
        assertThat(html(mail)).doesNotContain("휴대폰").doesNotContain("웹캠");
    }

    @Test
    @DisplayName("감독 없는 회차: 입장·동의·대기실 안내만 하고 감독 문구는 없다 (서버 추론 값이 켜져 있어도 감독 없으면 쓰지 않는다)")
    void invite_withoutProctoring_hasPlainGuide() {
        InviteMailService.Mail mail = service.invite(participant(false, true), "tok");

        assertBoth(mail, ENTRY_OPENS, "시험 시작 30분 전까지 입장해 주세요", "대기실");
        assertThat(mail.text()).doesNotContain("휴대폰").doesNotContain("웹캠").doesNotContain("감독").doesNotContain("전체 화면");
        assertThat(html(mail)).doesNotContain("휴대폰").doesNotContain("웹캠").doesNotContain("감독");
    }

    @Test
    @DisplayName("일정 변경 안내와 하루 전 알림에도 같은 입장 안내가 들어간다")
    void noticeAndReminder_carryEntryGuide() {
        ExamParticipant p = participant(true, true);

        assertBoth(service.notice(p, SessionNoticeDto.Kind.CHANGED), ENTRY_OPENS, "휴대폰 거치대");
        assertBoth(service.reminder(p), ENTRY_OPENS, "휴대폰 거치대");
        assertThat(service.reminder(p).text()).doesNotContain("카메라 점검을 마쳐");
    }

    @Test
    @DisplayName("취소 안내에는 입장 안내를 넣지 않는다")
    void canceledNotice_hasNoEntryGuide() {
        InviteMailService.Mail mail = service.notice(participant(true, true), SessionNoticeDto.Kind.CANCELED);

        assertThat(mail.text()).doesNotContain("입장 가능 시각");
        assertThat(html(mail)).doesNotContain("입장 가능 시각");
    }

    @Test
    @DisplayName("초대·변경 메일에는 일정 파일(PUBLISH), 취소 메일에는 CANCEL 일정 파일이 붙고 하루 전 알림에는 붙지 않는다")
    void calendarAttachedByKind() {
        ExamParticipant p = participant(true, true);

        assertThat(service.invite(p, "tok").calendarMethod()).isEqualTo("PUBLISH");
        assertThat(service.notice(p, SessionNoticeDto.Kind.CHANGED).calendarMethod()).isEqualTo("PUBLISH");
        assertThat(service.notice(p, SessionNoticeDto.Kind.CANCELED).calendarMethod()).isEqualTo("CANCEL");
        assertThat(service.reminder(p).calendar()).isNull();
        String ics = new String(service.invite(p, "tok").calendar(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(ics).contains("DTSTART:20261210T010000Z", "SUMMARY:백엔드 실전").doesNotContain("tok");
    }
}
