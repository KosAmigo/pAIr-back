package com.pair.domain.taskgen.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 문서 작성일을 본문 날짜에 맞춘다(기준 문서 5장 "작성일은 코드가 맞춘다", 6차 비개발 검토 2026-12-04, 9차 2026-12-05).
 * 작성일은 본문에 나오는 가장 이른 사건일 이후여야 하고(그 전에 쓴 글이 사건을 서술하면 안 된다),
 * 문서가 다루는 대상 기간(N부터 M까지의 M, "N월 월보"의 N월 말일)이 끝난 뒤여야 하며,
 * 가장 이른 기한 이전이어야 한다(기한이 작성일보다 앞서면 안 된다). 기한과 부딪치면 기한이 이긴다(작성일을 기한 하루 전으로).
 * 기한이 한 달 넘게 뒤이면 작성일을 기한 2주 전으로 당긴다(사건일 없는 문서의 작성일이 기한과 몇 달씩 벌어지지 않게).
 * 기한 날짜는 "기한·마감·까지·납기"가 든 줄의 날짜, 표에서는 머리글이 그런 말인 칸의 날짜다(표의 다른 날짜 칸은 보지 않는다).
 * 단 "N부터 M까지" 기간, "마감본·마감값" 같은 명사, 따옴표 안의 말은 기한 말로 세지 않는다(9차 6개 모두: "2026-04-01부터 2026-06-30까지"가
 * 기한 줄이 되어 작성일이 대상 기간 시작 전날로 밀렸다). 모델을 부르지 않는다
 */
final class DocDateFixService {

    private DocDateFixService() {}

    private static final Pattern ISO = Pattern.compile("(?<!\\d)((?:19|20)\\d{2})-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])(?!\\d)");
    private static final Pattern MONTH_DAY = Pattern.compile("(?<![\\d-])(1[0-2]|[1-9])월\\s*(3[01]|[12]\\d|[1-9])일");
    private static final Pattern DEADLINE_WORD = Pattern.compile("기한|마감|까지|납기|예정일");
    /** 이미 끝난 일을 말하는 표 줄("청구 및 입금 대조 완료"): 이 줄의 날짜는 기한 칸에 있어도 사건일이다(10차) */
    private static final Pattern FINISHED_ROW = Pattern.compile("완료|종료|확인|입금|마쳤|처리함");
    /** 과거형으로 끝나는 문장("…진행함", "…접수했다"). 앞날 말이 든 문장은 뺀다 */
    private static final Pattern PAST_END = Pattern.compile("(했다|했습니다|하였다|였다|었다|았다|됐다|되었다|함|됨|마침|받음)[.]?$");
    /** 기한이 아닌 쓰임의 "마감": 마감본, 마감값, 마감 자료 같은 명사 */
    private static final Pattern CLOSED_NOUN = Pattern.compile("마감\\s?(본|값|분|자료|대장|표|내역|실적|수치|결과|월|액)");
    /** "N부터 M까지" 기간 범위(앞날 말이 아니라 대상 기간) */
    private static final Pattern RANGE = Pattern.compile("부터([^\\n]{0,60}?)까지");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"\\n]*\"|“[^”\\n]*”|'[^'\\n]*'|‘[^’\\n]*’|「[^」\\n]*」");
    /** 앞날을 말하는 줄: 기간 범위나 월보 월이 있어도 대상 기간 끝으로 보지 않는다 */
    private static final Pattern PLAN_WORD = Pattern.compile("예정|계획|다음|차기|향후|편성|착수|추진|신청|접수|제출|시행|기한");
    /** "6월 월보", "2026년 6월분", "9월 정산" 처럼 대상월을 가리키는 말 */
    private static final Pattern TARGET_MONTH = Pattern.compile("(?:((?:19|20)\\d{2})년\\s*)?(1[0-2]|[1-9])월\\s*(?:월보|분(?![가-힣])|실적|정산|청구|결산)");
    /** 기한이 작성일보다 이만큼(일) 넘게 뒤이면 기한 N일 전으로 당긴다 */
    static final int GAP_DAYS = 30;
    static final int GAP_TARGET_DAYS = 14;

    /**
     * 본문 날짜 범위: earliestEvent(기한이 아닌 날짜 중 가장 이른 것), earliestDeadline(기한 날짜 중 가장 이른 것),
     * periodEnd(문서가 다루는 대상 기간의 끝날: 기간 범위의 끝 날짜, 대상월 말일 중 가장 늦은 것). 없으면 null
     */
    record Bounds(String earliestEvent, String earliestDeadline, String periodEnd, String latestPastEvent) {}

    /** 이 줄(칸)이 기한 줄인가: 따옴표 안의 말, "N부터 M까지" 기간, 마감본 같은 명사를 뺀 글에 기한 말이 있어야 한다 */
    static boolean isDeadlineText(String text) {
        String t = QUOTED.matcher(text).replaceAll(" ");
        t = RANGE.matcher(t).replaceAll(" ");
        t = CLOSED_NOUN.matcher(t).replaceAll(" ");
        return DEADLINE_WORD.matcher(t).find();
    }

    /** 이 줄이 가리키는 대상 기간의 끝날들(앞날 말이 든 줄은 없음) */
    private static List<String> periodEnds(String line) {
        List<String> out = new ArrayList<>();
        if (PLAN_WORD.matcher(line).find()) return out;
        Matcher r = RANGE.matcher(line);
        while (r.find()) {
            String last = null;
            for (String iso : dates(line.substring(Math.max(0, r.start() - 12), r.end()))) last = last == null || iso.compareTo(last) > 0 ? iso : last;
            if (last != null) out.add(last);
        }
        Matcher m = TARGET_MONTH.matcher(line);
        while (m.find()) {
            int year = m.group(1) == null ? Integer.parseInt(DocKindService.DEFAULT_YEAR) : Integer.parseInt(m.group(1));
            int mon = Integer.parseInt(m.group(2));
            out.add(java.time.YearMonth.of(year, mon).atEndOfMonth().toString());
        }
        return out;
    }

    static Bounds bounds(List<String> pages) {
        String event = null, deadline = null, periodEnd = null, latestPast = null;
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
                    // 기한 칸의 날짜는 기한이다. 단 줄이 이미 끝난 일("…완료")이면 그 날짜는 사건일이다. 기한 칸이 아닌 날짜 칸도 사건일이다(10차)
                    boolean finished = FINISHED_ROW.matcher(String.join(" ", cells)).find();
                    for (int c = 0; c < cells.size(); c++) {
                        boolean deadlineCell = c < header.size() && isDeadlineText(header.get(c));
                        for (String iso : dates(cells.get(c))) {
                            if (finished) {
                                event = min(event, iso);
                                latestPast = max(latestPast, iso);
                            } else if (deadlineCell) deadline = min(deadline, iso);
                            else event = min(event, iso);
                        }
                    }
                    continue;
                }
                header = List.of();
                boolean isDeadline = isDeadlineText(line);
                for (String iso : dates(line)) {
                    if (isDeadline) deadline = min(deadline, iso);
                    else event = min(event, iso);
                }
                if (!isDeadline && !PLAN_WORD.matcher(line).find()) {
                    for (String sentence : line.split("(?<=[.!?])\\s+")) {
                        if (!PAST_END.matcher(sentence.strip()).find()) continue;
                        for (String iso : dates(sentence)) latestPast = max(latestPast, iso);
                    }
                }
                for (String end : periodEnds(line)) if (periodEnd == null || end.compareTo(periodEnd) > 0) periodEnd = end;
            }
        }
        return new Bounds(event, deadline, periodEnd, latestPast);
    }

    /** 작성일이 본문 날짜와 맞게 고친 날짜(고칠 것이 없으면 그대로) */
    static String reconcile(String date, List<String> pages) {
        if (date == null || !ISO.matcher(date).matches()) return date;
        Bounds b = bounds(pages);
        String out = date;
        if (b.earliestEvent() != null && out.compareTo(b.earliestEvent()) < 0) out = b.earliestEvent();
        // 대상 기간이 끝난 다음 날이 하한이다. 기한이 그보다 앞이면(기간 끝이 기한과 겹치면) 기한이 이기므로 하한을 쓰지 않는다
        String after = b.periodEnd() == null ? null : LocalDate.parse(b.periodEnd()).plusDays(1).toString();
        if (after != null && (b.earliestDeadline() == null || after.compareTo(b.earliestDeadline()) < 0) && out.compareTo(after) < 0) out = after;
        // 과거형으로 쓴 사건 중 가장 늦은 날짜 이후에 써야 한다(그 전에 쓴 글이 일어난 일을 서술하면 안 된다)
        String past = b.latestPastEvent();
        if (past != null && out.compareTo(past) < 0) out = past;
        String deadline = b.earliestDeadline();
        // 첫 기한이 이미 서술된 사건일과 같거나 앞이면 기한이 이기지 않는다(작성일을 기한 전으로 눌러 사건보다 앞서게 하지 않는다)
        if (deadline == null || (past != null && deadline.compareTo(past) <= 0)) return out;
        LocalDate due = LocalDate.parse(deadline);
        LocalDate floor = b.earliestEvent() == null ? LocalDate.MIN : LocalDate.parse(b.earliestEvent());
        if (out.compareTo(deadline) >= 0) {
            out = weekdayBefore(due.minusDays(1), floor).toString();
        } else if (java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(out), due) > GAP_DAYS) {
            LocalDate target = weekdayBefore(due.minusDays(GAP_TARGET_DAYS), LocalDate.MIN);
            if (past != null && target.isBefore(LocalDate.parse(past))) target = LocalDate.parse(past);
            if (target.isBefore(floor)) target = floor;
            out = target.toString();
        }
        return out;
    }

    /** d 이전(d 포함) 가장 가까운 평일. floor 보다 앞서게 되면 d 그대로 */
    private static LocalDate weekdayBefore(LocalDate d, LocalDate floor) {
        LocalDate weekday = d;
        while (weekday.getDayOfWeek() == DayOfWeek.SATURDAY || weekday.getDayOfWeek() == DayOfWeek.SUNDAY) weekday = weekday.minusDays(1);
        return weekday.isBefore(floor) ? d : weekday;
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

    private static String max(String a, String b) {
        return a == null || b.compareTo(a) > 0 ? b : a;
    }
}
