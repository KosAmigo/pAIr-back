package com.pair.domain.taskgen.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 문서 작성일을 본문 날짜에 맞춘다(기준 문서 5장 "작성일은 코드가 맞춘다", 6차 비개발 검토 2026-12-04).
 * 작성일은 본문에 나오는 가장 이른 사건일 이후여야 하고(그 전에 쓴 글이 사건을 서술하면 안 된다),
 * 가장 이른 기한 이전이어야 한다(기한이 작성일보다 앞서면 안 된다). 둘이 부딪치면 기한이 이긴다(작성일을 기한 하루 전으로).
 * 기한 날짜는 "기한·마감·까지·납기"가 든 줄의 날짜, 표에서는 머리글이 그런 말인 칸의 날짜다(표의 다른 날짜 칸은 보지 않는다). 모델을 부르지 않는다
 */
final class DocDateFixService {

    private DocDateFixService() {}

    private static final Pattern ISO = Pattern.compile("(?<!\\d)((?:19|20)\\d{2})-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])(?!\\d)");
    private static final Pattern MONTH_DAY = Pattern.compile("(?<![\\d-])(1[0-2]|[1-9])월\\s*(3[01]|[12]\\d|[1-9])일");
    private static final Pattern DEADLINE_WORD = Pattern.compile("기한|마감|까지|납기");

    /** 본문 날짜 범위: earliestEvent(기한이 아닌 날짜 중 가장 이른 것), earliestDeadline(기한 날짜 중 가장 이른 것). 없으면 null */
    record Bounds(String earliestEvent, String earliestDeadline) {}

    static Bounds bounds(List<String> pages) {
        String event = null, deadline = null;
        boolean first = true;
        List<String> header = List.of();
        for (String page : pages == null ? List.<String>of() : pages) {
            String text = page == null ? "" : page;
            if (first) { // 첫 쪽 맨 앞 머리 정보 블록(첫 빈 줄까지)은 본문이 아니다
                String[] parts = text.split("\\R\\s*\\R", 2);
                text = parts.length < 2 ? "" : parts[1];
                first = false;
            }
            for (String line : text.split("\\R")) {
                String t = line.strip();
                if (t.startsWith("|")) {
                    List<String> cells = cells(t);
                    if (t.matches("\\|[\\s:|-]+\\|?")) continue;
                    if (header.isEmpty()) {
                        header = cells;
                        continue;
                    }
                    // 표의 날짜 칸은 사건일로 쓰지 않는다(계획 날짜가 들어 있어 작성일을 끌어올리면 안 된다). 기한 칸만 기한으로 본다
                    for (int c = 0; c < cells.size(); c++) {
                        if (c >= header.size() || !DEADLINE_WORD.matcher(header.get(c)).find()) continue;
                        for (String iso : dates(cells.get(c))) deadline = min(deadline, iso);
                    }
                    continue;
                }
                header = List.of();
                boolean isDeadline = DEADLINE_WORD.matcher(line).find();
                for (String iso : dates(line)) {
                    if (isDeadline) deadline = min(deadline, iso);
                    else event = min(event, iso);
                }
            }
        }
        return new Bounds(event, deadline);
    }

    /** 작성일이 본문 날짜와 맞게 고친 날짜(고칠 것이 없으면 그대로) */
    static String reconcile(String date, List<String> pages) {
        if (date == null || !ISO.matcher(date).matches()) return date;
        Bounds b = bounds(pages);
        String out = date;
        if (b.earliestEvent() != null && out.compareTo(b.earliestEvent()) < 0) out = b.earliestEvent();
        if (b.earliestDeadline() != null && out.compareTo(b.earliestDeadline()) >= 0) {
            LocalDate d = LocalDate.parse(b.earliestDeadline()).minusDays(1);
            LocalDate floor = b.earliestEvent() == null ? LocalDate.MIN : LocalDate.parse(b.earliestEvent());
            LocalDate weekday = d;
            while (weekday.getDayOfWeek() == DayOfWeek.SATURDAY || weekday.getDayOfWeek() == DayOfWeek.SUNDAY) weekday = weekday.minusDays(1);
            out = (weekday.isBefore(floor) ? d : weekday).toString();
        }
        return out;
    }

    private static List<String> cells(String row) {
        String t = row.strip();
        if (t.startsWith("|")) t = t.substring(1);
        if (t.endsWith("|")) t = t.substring(0, t.length() - 1);
        List<String> out = new ArrayList<>();
        for (String c : t.split("\\|", -1)) out.add(c.strip());
        return out;
    }

    private static List<String> dates(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = ISO.matcher(text);
        while (m.find()) out.add(m.group());
        Matcher md = MONTH_DAY.matcher(text);
        while (md.find()) {
            out.add(DocKindService.DEFAULT_YEAR + "-" + String.format("%02d", Integer.parseInt(md.group(1))) + "-" + String.format("%02d", Integer.parseInt(md.group(2))));
        }
        return out;
    }

    private static String min(String a, String b) {
        return a == null || b.compareTo(a) < 0 ? b : a;
    }
}
