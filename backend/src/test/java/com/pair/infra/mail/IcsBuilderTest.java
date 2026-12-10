package com.pair.infra.mail;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class IcsBuilderTest {
    private static final Instant NOW = Instant.parse("2026-12-09T00:00:00Z");
    private static final Instant START = Instant.parse("2026-12-10T01:00:00Z");
    private static final Instant END = Instant.parse("2026-12-10T03:00:00Z");

    private static String build(String title, boolean canceled) {
        var event = new IcsBuilder.Event("session-1@pair", title, "설명", START, END, 7, canceled, 30);
        return new String(IcsBuilder.build(event, NOW), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("시험 일정은 UTC 시각과 고정 UID, 30분 전 알림을 가진 PUBLISH 이벤트가 된다")
    void build_confirmedEvent() {
        String ics = build("백엔드 실전", false);

        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\n").endsWith("END:VCALENDAR\r\n")
                .contains("METHOD:PUBLISH", "UID:session-1@pair", "SEQUENCE:7", "DTSTART:20261210T010000Z",
                        "DTEND:20261210T030000Z", "STATUS:CONFIRMED", "TRIGGER:-PT30M", "SUMMARY:백엔드 실전");
    }

    @Test
    @DisplayName("취소 일정은 같은 UID 로 CANCEL 을 보내고 알림은 넣지 않는다")
    void build_canceledEvent() {
        String ics = build("백엔드 실전", true);

        assertThat(ics).contains("METHOD:CANCEL", "STATUS:CANCELLED", "UID:session-1@pair").doesNotContain("VALARM");
    }

    @Test
    @DisplayName("제목의 쉼표·세미콜론·줄바꿈은 이스케이프해 문법을 깨지 못한다")
    void escape_breaksNothing() {
        String ics = build("A,B;C\nEND:VEVENT", false);

        assertThat(ics).contains("SUMMARY:A\\,B\\;C\\nEND:VEVENT");
        assertThat(java.util.Arrays.stream(ics.split("\r\n")).filter("END:VEVENT"::equals)).hasSize(1);
    }

    @Test
    @DisplayName("긴 줄은 75바이트 안에서 접고 한글 글자를 가르지 않는다")
    void fold_keepsBytesAndCharacters() {
        String folded = IcsBuilder.fold("SUMMARY:" + "가".repeat(60));

        for (String line : folded.split("\r\n")) {
            assertThat(line.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(75);
        }
        assertThat(folded.replace("\r\n ", "")).isEqualTo("SUMMARY:" + "가".repeat(60));
    }
}
