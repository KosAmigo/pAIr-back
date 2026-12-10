package com.pair.infra.mail;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 메일에 붙이는 일정 파일(.ics, RFC 5545). 시험 한 건을 캘린더 이벤트 하나로 만든다.
 * UID 는 회차마다 고정이라 일정 변경·취소 메일의 파일이 같은 이벤트를 덮어쓰고, SEQUENCE 가 클수록 최신이다.
 * 개인 입장 링크는 캘린더가 다른 사람과 공유될 수 있어 넣지 않는다.
 */
public final class IcsBuilder {
    public static final String CONTENT_TYPE = "text/calendar; charset=UTF-8; method=";
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final int FOLD_AT = 75;

    private IcsBuilder() {
    }

    /** 이벤트 하나. sequence 는 같은 uid 안에서 바뀔 때마다 커져야 한다 */
    public record Event(String uid, String title, String description, Instant start, Instant end,
            int sequence, boolean canceled, int alarmMinutesBefore) {
    }

    public static String method(Event e) {
        return e.canceled() ? "CANCEL" : "PUBLISH";
    }

    public static byte[] build(Event e, Instant now) {
        List<String> lines = new ArrayList<>(List.of(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//pAIr//Exam//KO",
                "CALSCALE:GREGORIAN",
                "METHOD:" + method(e),
                "BEGIN:VEVENT",
                "UID:" + e.uid(),
                "DTSTAMP:" + UTC.format(now),
                "SEQUENCE:" + e.sequence(),
                "DTSTART:" + UTC.format(e.start()),
                "DTEND:" + UTC.format(e.end()),
                "SUMMARY:" + escape(e.title()),
                "DESCRIPTION:" + escape(e.description()),
                "STATUS:" + (e.canceled() ? "CANCELLED" : "CONFIRMED")));
        if (!e.canceled() && e.alarmMinutesBefore() > 0) {
            lines.addAll(List.of(
                    "BEGIN:VALARM",
                    "ACTION:DISPLAY",
                    "DESCRIPTION:" + escape(e.title()),
                    "TRIGGER:-PT" + e.alarmMinutesBefore() + "M",
                    "END:VALARM"));
        }
        lines.addAll(List.of("END:VEVENT", "END:VCALENDAR"));
        StringBuilder out = new StringBuilder();
        for (String line : lines) out.append(fold(line)).append("\r\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** 값 안의 줄바꿈과 구분 글자는 문법을 깨므로 이스케이프한다 (제목·설명은 사용자가 넣은 값) */
    static String escape(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
                .replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n");
    }

    /** 한 줄은 75바이트까지, 넘으면 CRLF + 공백으로 이어 쓴다. 한글 한 글자(3바이트)를 가르지 않는다 */
    static String fold(String line) {
        StringBuilder out = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < line.length(); ) {
            int cp = line.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int size = ch.getBytes(StandardCharsets.UTF_8).length;
            // 이어지는 줄은 앞 공백 1바이트가 한도에 포함된다
            if (bytes + size > FOLD_AT) {
                out.append("\r\n ");
                bytes = 1;
            }
            out.append(ch);
            bytes += size;
            i += Character.charCount(cp);
        }
        return out.toString();
    }
}
