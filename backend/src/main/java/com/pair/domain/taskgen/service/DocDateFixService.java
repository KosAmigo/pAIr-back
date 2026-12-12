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
    /** 이미 끝난 일을 말하는 상태 칸 값("완료", "입금 확인"): 이 줄의 날짜는 기한 칸에 있어도 사건일이다(10차) */
    private static final Pattern FINISHED_ROW = Pattern.compile("완료|종료|확인|입금|마쳤|처리함");
    /**
     * 상태류 머리글(상태, 진행, 현황, 결과). FINISHED_ROW 는 이 칸의 값에만 쓴다. 회의록 결정, 후속 조치 표의 "원천 항목 확인" 같은 업무 문장에 걸리면
     * 기한이 사건일이 되어 작성일이 기한 뒤에 남는다(11차 391, 399, 400, 401)
     */
    private static final Pattern STATUS_HEADER = Pattern.compile("상태|진행|현황|결과");
    /** 14차: 상태 칸에 끝난 일과 앞날이 함께 있는 값("협의 완료, 인쇄물 전달 예정")은 아직 끝나지 않은 행이다 */
    private static final Pattern STILL_OPEN = Pattern.compile("예정|계획|준비|\\s중(?:[.,\\s]|$)");

    private static boolean finishedStatus(String cell) {
        return FINISHED_ROW.matcher(cell).find() && !STILL_OPEN.matcher(cell).find();
    }
    /** 과거형으로 끝나는 문장("…진행함", "…접수했다", "…살펴봄", "…마쳤습니다"). 앞날 말이 든 문장은 뺀다 */
    private static final Pattern PAST_END = Pattern.compile("(했다|했습니다|하였다|였다|었다|았다|됐다|되었다|함|됨|마침|받음|살펴봄|해 봄|둠|겼음|냄|져옴|쳤습니다|었습니다|았습니다|였습니다|겼습니다|겼다|렸다|냈다|왔다|폈다|썼다|췄다|렸습니다|냈습니다|썼습니다)[.]?$");
    /** 앞날, 의무, 요청을 말하는 끝말(기한 말이 없어도 이 문장의 날짜는 한 일이 아니다) */
    private static final Pattern FUTURE_VERB = Pattern.compile("하겠|할 것|하려|바랍니다|바람|요청|부탁|예정|계획");
    /** 12차: "08-31까지 접수된 20건", "09-11까지 반영한 이수율"처럼 이미 끝난 일을 꾸미는 말. 이런 줄의 "까지" 날짜는 기한이 아니라 지난 사건일이다 */
    private static final Pattern PAST_MOD = Pattern.compile("(접수된|접수한|반영한|반영된|집계한|집계된|들어온|마친|받은|제출된|완료된)\\s");
    /** 12차: 보고서 건의, 계획 표의 앞날 행 끝말("~일정으로 둠", "~계획", "~제안함", "~예정") */
    // 14차: "…검토하는 안", "…살펴보는 안" 끝말도 앞날 행이다(459 건의 표 머리글이 "날짜"라 날짜 머리글 규칙에도 안 걸려 4행이 작성일 10-16 앞에 남았다)
    private static final Pattern PLAN_ROW_END = Pattern.compile("(일정|계획|예정|제안함|건의함|제안|둠|배치함)[.]?$|[는할]\\s*안[.]?$");
    /** 12차: 작성일에서 이만큼(일) 넘게 벗어난 날짜는 오류로 보고 작성일 가까이로 당긴다 */
    static final int FAR_DAYS = 90;
    /** 기한이 아닌 쓰임의 "마감": 마감본, 마감값, 마감 자료 같은 명사 */
    private static final Pattern CLOSED_NOUN = Pattern.compile("마감\\s?(본|값|분|자료|대장|표|내역|실적|수치|결과|월|액|대조|처리|확인|점검|검토|정리|작업|용|반영|입력|보고|건|안건|상태|집계|서식|화면|회의)");
    /** 날짜가 기한이 아닌 사건 문장임을 정하는 말이 없는 "마감", "까지"만 든 과거형 문장. 기한, 납기, 예정일이 직접 있으면 기한이다 */
    private static final Pattern OBLIGATION = Pattern.compile("야\\s?(함|한다|합니다|됨)|할 것|하기로|하도록|할 예정|한다[.]?$");
    private static final Pattern STRONG_DEADLINE_WORD =Pattern.compile("기한|납기|예정일");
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
    record Bounds(String earliestEvent, String earliestDeadline, String periodEnd, String latestPastEvent, String latestAny) {}

    /** 이 줄(칸)이 기한 줄인가: 따옴표 안의 말, "N부터 M까지" 기간, 마감본 같은 명사를 뺀 글에 기한 말이 있어야 한다 */
    static boolean isDeadlineText(String text) {
        String t = QUOTED.matcher(text).replaceAll(" ");
        t = RANGE.matcher(t).replaceAll(" ");
        t = CLOSED_NOUN.matcher(t).replaceAll(" ");
        for (String sentence : t.split("(?<=[.!?])\\s+")) {
            String s = sentence.strip();
            if (!DEADLINE_WORD.matcher(s).find()) continue;
            // 과거형으로 끝나는 문장("…마감 검토에서 구분함.")의 "마감", "까지"는 지난 사건 말이다
            if (PAST_END.matcher(s).find() && !OBLIGATION.matcher(s).find() && !STRONG_DEADLINE_WORD.matcher(s).find()) continue;
            return true;
        }
        return false;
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
            int year = m.group(1) == null ? GenYearService.year() : Integer.parseInt(m.group(1));
            int mon = Integer.parseInt(m.group(2));
            out.add(java.time.YearMonth.of(year, mon).atEndOfMonth().toString());
        }
        return out;
    }

    static Bounds bounds(List<String> pages) {
        String event = null, deadline = null, periodEnd = null, latestPast = null, latestAny = null;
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
                    boolean finished = false;
                    for (int c = 0; c < cells.size() && c < header.size(); c++) {
                        if (STATUS_HEADER.matcher(header.get(c)).find() && finishedStatus(cells.get(c))) finished = true;
                    }
                    for (int c = 0; c < cells.size(); c++) {
                        boolean deadlineCell = c < header.size() && isDeadlineText(header.get(c));
                        for (String iso : dates(cells.get(c))) {
                            latestAny = max(latestAny, iso);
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
                // 기한 판정은 문장 단위다: 기한 말이 없는 문장의 날짜는 같은 줄에 기한 문장이 붙어 있어도 사건일이다(20차 local-side-dish)
                for (String sentence : line.split("(?<=[.!?])\\s+")) {
                    boolean pastMod = PAST_MOD.matcher(sentence).find();
                    boolean isDeadline = isDeadlineText(sentence) && !pastMod;
                    for (String iso : dates(sentence)) {
                        latestAny = max(latestAny, iso);
                        if (isDeadline) deadline = min(deadline, iso);
                        else event = min(event, iso);
                    }
                    if ((pastMod || (!isDeadline && !PLAN_WORD.matcher(sentence).find())) && (isNarrated(sentence) || pastMod)) {
                        for (String iso : dates(sentence)) latestPast = max(latestPast, iso);
                    }
                }
                for (String end : periodEnds(line)) if (periodEnd == null || end.compareTo(periodEnd) > 0) periodEnd = end;
            }
        }
        return new Bounds(event, deadline, periodEnd, latestPast, latestAny);
    }

    /** 앞날이나 기한을 말하는 문장(과거형 끝말이어도 그 날짜는 서술한 사건일이 아니다). "마감 대조"처럼 사건에 붙은 "마감"은 기한이 아니다 */
    private static final Pattern ASSIGNEE_DATE = Pattern.compile("^\\s*(?:[-*]\\s*)?(?:담당자?|확인자?|작성자?|결재자?|검토자?)[^\\n|/]{0,30}/\\s*(?:(?:19|20)\\d{2}-\\d{2}-\\d{2}|\\d{1,2}월\\s*\\d{1,2}일)\\s*$");
    private static final Pattern FUTURE_SENTENCE =Pattern.compile("기한|까지|납기|예정|계획");

    /**
     * 과거형으로 끝나는 본문 문장(표와 머리 정보 밖)에 적힌 가장 늦은 날짜. bounds 와 달리 "접수", "제출" 같은 앞날 말이 줄에 있어도 문장이 과거형이면 센다
     * (18차: "마감 대조에서는 2026-10-22 … 확인함"이 작성일 10-09 문서에 남았다). 기한 문장은 뺀다. 없으면 null
     */
    static String latestNarrated(List<String> pages) {
        String latest = null;
        for (NarratedHit h : narratedHits(pages)) latest = max(latest, h.iso());
        return latest;
    }

    /** 한 일로 서술된 날짜와 그 날짜가 든 문장(표 행은 행 전체) */
    record NarratedHit(String iso, String text) {}

    /**
     * 이 문장이 한 일을 서술하는가. 과거형 끝말이거나, 기한 말, 앞날 말, 의무 말이 없는 문장이다(끝말 목록에 없는 "옮겼다"류도 잡으려고
     * 기한 말이 없는 문장의 날짜는 사건으로 본다, 20차 food-bank)
     */
    static boolean isNarrated(String sentence) {
        String s = sentence.strip();
        if (FUTURE_SENTENCE.matcher(QUOTED.matcher(s).replaceAll(" ")).find()) return false;
        if (PAST_END.matcher(s).find()) return true;
        return !PLAN_WORD.matcher(s).find() && !OBLIGATION.matcher(s).find() && !FUTURE_VERB.matcher(s).find() && !PLAN_ROW_END.matcher(s).find();
    }

    static List<NarratedHit> narratedHits(List<String> pages) {
        List<NarratedHit> hits = new ArrayList<>();
        boolean first = true;
        for (String page : pages == null ? List.<String>of() : pages) {
            String text = page == null ? "" : page;
            if (first) {
                String[] parts = text.split("\\R\\s*\\R", 2);
                text = parts.length < 2 ? "" : parts[1];
                first = false;
            }
            List<String> header = List.of();
            for (String line : text.split("\\R")) {
                String t = line.strip();
                if (t.startsWith("|")) {
                    // 표 행: 기한 칸, 앞날 행, 앞날 말이 든 칸이 아닌 칸의 날짜는 한 일의 날짜다
                    if (t.matches("\\|[\\s:|-]+\\|?")) continue;
                    List<String> cells = cells(t);
                    if (header.isEmpty()) { header = cells; continue; }
                    if (planKind(header, cells) != 0) continue;
                    for (int c = 0; c < cells.size(); c++) {
                        boolean deadlineCell = c < header.size() && (isDeadlineText(header.get(c)) || PLAN_DATE_HEADER.matcher(header.get(c)).find());
                        if (deadlineCell || FUTURE_SENTENCE.matcher(QUOTED.matcher(cells.get(c)).replaceAll(" ")).find()) continue;
                        for (String iso : dates(cells.get(c))) hits.add(new NarratedHit(iso, t));
                    }
                    continue;
                }
                header = List.of();
                if (ASSIGNEE_DATE.matcher(line).find()) { // "담당자 윤지원 차장 / 2026-09-01"
                    for (String iso : dates(line)) hits.add(new NarratedHit(iso, t));
                    continue;
                }
                for (String sentence : line.split("(?<=[.!?])\\s+")) {
                    if (!isNarrated(sentence)) continue;
                    for (String iso : dates(sentence)) hits.add(new NarratedHit(iso, sentence.strip()));
                }
            }
        }
        return hits;
    }

    /** 작성일이 본문 날짜와 맞게 고친 날짜(고칠 것이 없으면 그대로) */
    static String reconcile(String date, List<String> pages) {
        if (date == null || !DateParseService.valid(date)) return date;
        Bounds b = bounds(pages);
        String out = date;
        if (b.earliestEvent() != null && out.compareTo(b.earliestEvent()) < 0) out = b.earliestEvent();
        // 대상 기간이 끝난 다음 날이 하한이다. 기한이 그보다 앞이면(기간 끝이 기한과 겹치면) 기한이 이기므로 하한을 쓰지 않는다
        String after = b.periodEnd() == null ? null : LocalDate.parse(b.periodEnd()).plusDays(1).toString();
        if (after != null && (b.earliestDeadline() == null || after.compareTo(b.earliestDeadline()) < 0) && out.compareTo(after) < 0) out = after;
        // 과거형으로 쓴 사건 중 가장 늦은 날짜 이후에 써야 한다(그 전에 쓴 글이 일어난 일을 서술하면 안 된다)
        String past = b.latestPastEvent();
        if (past != null && out.compareTo(past) < 0) out = past;
        // 작성일이 본문의 가장 늦은 날짜보다 한 달 넘게 뒤이면 본문 끝 다음 평일로 당긴다(11차: 본문 04-30 현재인데 작성일 08-17). 사건, 대상 기간 하한은 지킨다
        if (b.latestAny() != null && java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(b.latestAny()), LocalDate.parse(out)) > GAP_DAYS) {
            String pulled = weekdayAfter(LocalDate.parse(b.latestAny()).plusDays(1)).toString();
            for (String low : new String[] {b.earliestEvent(), after, past}) if (low != null && pulled.compareTo(low) < 0) pulled = low;
            if (pulled.compareTo(out) < 0) out = pulled;
        }
        String deadline = b.earliestDeadline();
        // 첫 기한이 이미 서술된 사건일과 같거나 앞이면 기한이 이기지 않는다(작성일을 기한 전으로 눌러 사건보다 앞서게 하지 않는다)
        if (deadline == null || (past != null && deadline.compareTo(past) <= 0)) return out;
        LocalDate due = LocalDate.parse(deadline);
        LocalDate floor = b.earliestEvent() == null ? LocalDate.MIN : LocalDate.parse(b.earliestEvent());
        if (out.compareTo(deadline) >= 0) {
            // 기한 전날이 사건일보다 앞이면 작성일을 사건일 아래로 내리지 않는다(기한은 shiftDeadlines 가 뒤로 민다)
            if (!due.minusDays(1).isBefore(floor)) out = weekdayBefore(due.minusDays(1), floor).toString();
        } else if (java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(out), due) > GAP_DAYS) {
            LocalDate target = weekdayBefore(due.minusDays(GAP_TARGET_DAYS), LocalDate.MIN);
            if (past != null && target.isBefore(LocalDate.parse(past))) target = LocalDate.parse(past);
            if (target.isBefore(floor)) target = floor;
            out = target.toString();
        }
        return out;
    }

    /** d 이후(d 포함) 가장 가까운 평일 */
    private static LocalDate weekdayAfter(LocalDate d) {
        LocalDate weekday = d;
        while (weekday.getDayOfWeek() == DayOfWeek.SATURDAY || weekday.getDayOfWeek() == DayOfWeek.SUNDAY) weekday = weekday.plusDays(1);
        return weekday;
    }

    private static final Pattern ANY_DATE = Pattern.compile("(?<!\\d)((?:19|20)\\d{2})-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])(?!\\d)|(?<![\\d-])(1[0-2]|[1-9])월\\s*(3[01]|[12]\\d|[1-9])일");
    private static final Pattern UNTIL_AFTER = Pattern.compile("^\\s*(까지|이내)");
    private static final Pattern DEADLINE_BEFORE = Pattern.compile("(기한|마감)[^\\d\\n]{0,8}$");

    /** 글 안의 날짜(yyyy-MM-dd 와 "N월 N일")를 days 일 옮긴다. only 가 true 이면 "까지" 앞이거나 "기한" 바로 뒤인 날짜만 옮긴다 */
    private static String shiftDates(String text, long days, boolean onlyDeadlinePhrase) {
        Matcher m = ANY_DATE.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            if (onlyDeadlinePhrase && !UNTIL_AFTER.matcher(text.substring(m.end())).find()
                    && !DEADLINE_BEFORE.matcher(text.substring(Math.max(0, m.start() - 12), m.start())).find()) continue;
            sb.append(text, last, m.start());
            // 달력에 없는 날짜(2월 30일 등)는 옮기지 않고 그대로 둔다
            if (m.group(1) != null) {
                sb.append(DateParseService.iso(m.group()).map(d -> d.plusDays(days).toString()).orElse(m.group()));
            } else {
                sb.append(DateParseService.of(GenYearService.year(), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)))
                        .map(d -> d.plusDays(days)).map(d -> d.getMonthValue() + "월 " + d.getDayOfMonth() + "일").orElse(m.group()));
            }
            last = m.end();
        }
        return sb.append(text.substring(last)).toString();
    }

    /**
     * 작성일 이후여야 하는 기한이 작성일과 같거나 앞서면(사건 날짜가 작성일을 위로 밀어 올려 기한이 졌을 때) 기한 날짜들을 같은 간격으로 뒤로 민다.
     * 기한 칸의 표 날짜와 "까지", "기한" 말이 붙은 날짜만 옮기고 다른 날짜는 그대로 둔다. 11차: 회의록 결정, 후속 조치 기한이 회의 일시보다 앞
     */
    static List<String> shiftDeadlines(List<String> pagesIn, String date) {
        List<String> pages = shiftPlanRows(pagesIn, date);
        if (pages == null || date == null || !DateParseService.valid(date)) return pages;
        String earliest = bounds(pages).earliestDeadline();
        if (earliest == null || earliest.compareTo(date) > 0) return pages;
        long days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(earliest), weekdayAfter(LocalDate.parse(date).plusDays(1)));
        List<String> out = new ArrayList<>();
        boolean first = true;
        List<String> header = List.of();
        for (String page : pages) {
            StringBuilder sb = new StringBuilder();
            String[] lines = (page == null ? "" : page).split("\n", -1);
            boolean inHead = first;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (i > 0) sb.append('\n');
                if (inHead) { // 첫 쪽 머리 정보 블록(첫 빈 줄까지)은 건드리지 않는다
                    if (line.isBlank()) inHead = false;
                    sb.append(line);
                    continue;
                }
                String t = line.strip();
                if (t.startsWith("|")) {
                    if (t.matches("\\|[\\s:|-]+\\|?")) { sb.append(line); continue; }
                    List<String> cells = cells(t);
                    if (header.isEmpty()) { header = cells; sb.append(line); continue; }
                    boolean finished = false;
                    for (int c = 0; c < cells.size() && c < header.size(); c++) {
                        if (STATUS_HEADER.matcher(header.get(c)).find() && finishedStatus(cells.get(c))) finished = true;
                    }
                    List<String> fixed = new ArrayList<>();
                    for (int c = 0; c < cells.size(); c++) {
                        fixed.add(!finished && c < header.size() && isDeadlineText(header.get(c)) ? shiftDates(cells.get(c), days, false) : cells.get(c));
                    }
                    sb.append("| ").append(String.join(" | ", fixed)).append(" |");
                    continue;
                }
                header = List.of();
                sb.append(mapSentences(line, DocDateFixService::isDeadlineText, s -> shiftDates(s, days, true)));
            }
            first = false;
            out.add(sb.toString());
        }
        return out;
    }

    /**
     * 본문 날짜(머리 정보 밖)의 연도가 모두 한 해이고 그 해가 year 보다 앞서면 그 연도를 year 로 바꾼다(11차 401: 본문이 2024년인데 문서번호, 작성일은 2026).
     * 연도가 둘 이상 섞인 문서(지난해 비교)는 건드리지 않는다
     */
    static List<String> withYear(List<String> pages, String year) {
        if (pages == null || year == null) return pages;
        java.util.Set<String> years = new java.util.TreeSet<>();
        boolean first = true;
        for (String page : pages) {
            String text = page == null ? "" : page;
            if (first) {
                String[] parts = text.split("\\R\\s*\\R", 2);
                text = parts.length < 2 ? "" : parts[1];
                first = false;
            }
            Matcher m = ISO.matcher(text);
            while (m.find()) years.add(m.group(1));
        }
        if (years.size() != 1 || years.iterator().next().compareTo(year) >= 0) return pages; // 앞선 해(옛 연도)만 맞춘다
        String old = years.iterator().next();
        List<String> out = new ArrayList<>();
        first = true;
        for (String page : pages) {
            String text = page == null ? "" : page;
            String head = "";
            if (first) {
                int cut = text.split("\\R\\s*\\R", 2)[0].length();
                head = text.substring(0, cut);
                text = text.substring(cut);
                first = false;
            }
            // 연도만 바꾸되 윤일(02-29)이 없는 해가 되면 LocalDate.withYear 가 28일로 보정한다. 읽을 수 없는 날짜는 그대로 둔다
            out.add(head + ISO.matcher(text).replaceAll(r -> r.group(1).equals(old) ? DateParseService.withYear(r.group(), Integer.parseInt(year)).orElse(r.group()) : r.group()));
        }
        return out;
    }

    /**
     * 12차 421: 작성일 11-20인데 조치 기한이 2027-03-02~05. 작성일(anchor)보다 FAR_DAYS(90일) 넘게 뒤인 본문 날짜는 오류로 보고
     * 작성일 다음 평일부터 같은 간격으로 당긴다. 앞선 날짜(지난 기록)는 건드리지 않는다. 바뀐 것이 없으면 같은 목록
     */
    static List<String> pullFarDates(List<String> pages, String anchor) {
        if (pages == null || anchor == null || !DateParseService.valid(anchor)) return pages;
        LocalDate base = LocalDate.parse(anchor);
        LocalDate limit = base.plusDays(FAR_DAYS);
        LocalDate[] first = new LocalDate[1];
        mapDeadlineText(pages, text -> {
            Matcher m = ISO.matcher(text);
            while (m.find()) {
                LocalDate d = DateParseService.iso(m.group()).orElse(null);
                if (d == null) continue;
                if (d.isAfter(limit) && (first[0] == null || d.isBefore(first[0]))) first[0] = d;
            }
            return text;
        });
        if (first[0] == null) return pullStrayDates(pages, anchor);
        long gap = java.time.temporal.ChronoUnit.DAYS.between(first[0], weekdayAfter(base.plusDays(1)));
        return pullStrayDates(mapDeadlineText(pages, text -> ISO.matcher(text).replaceAll(r -> {
            LocalDate d = DateParseService.iso(r.group()).orElse(null);
            return d != null && d.isAfter(limit) ? d.plusDays(gap).toString() : r.group();
        })), anchor);
    }

    /**
     * 기한 칸(머리글이 기한 말인 표 칸)과 기한 줄의 글에만 fn 을 적용한다. 머리 정보 블록, 사건 날짜(기한이 아닌 칸·줄)는 건드리지 않는다.
     * 지난 사건이 작성일보다 뒤인 문서(작성일을 본문에 맞추는 경우)와 헷갈리지 않게 기한만 본다
     */
    private static List<String> mapDeadlineText(List<String> pages, java.util.function.UnaryOperator<String> fn) {
        List<String> out = new ArrayList<>();
        boolean first = true;
        List<String> header = List.of();
        for (String page : pages) {
            StringBuilder sb = new StringBuilder();
            String[] lines = (page == null ? "" : page).split("\n", -1);
            boolean inHead = first;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (i > 0) sb.append('\n');
                if (inHead) {
                    if (line.isBlank()) inHead = false;
                    sb.append(line);
                    continue;
                }
                String t = line.strip();
                if (t.startsWith("|")) {
                    if (t.matches("\\|[\\s:|-]+\\|?")) { sb.append(line); continue; }
                    List<String> cells = cells(t);
                    if (header.isEmpty()) { header = cells; sb.append(line); continue; }
                    List<String> fixed = new ArrayList<>();
                    for (int c = 0; c < cells.size(); c++) fixed.add(c < header.size() && isDeadlineText(header.get(c)) ? fn.apply(cells.get(c)) : cells.get(c));
                    sb.append("| ").append(String.join(" | ", fixed)).append(" |");
                    continue;
                }
                header = List.of();
                sb.append(mapSentences(line, s -> isDeadlineText(s) && !PAST_MOD.matcher(s).find(), fn));
            }
            first = false;
            out.add(sb.toString());
        }
        return out;
    }

    /** 줄을 문장으로 나눠 pick 인 문장에만 fn 을 적용한다(기한 문장 옆의 사건 문장 날짜는 건드리지 않는다). 공백은 그대로 보존 */
    private static String mapSentences(String line, java.util.function.Predicate<String> pick, java.util.function.UnaryOperator<String> fn) {
        StringBuilder sb = new StringBuilder();
        for (String piece : line.split("(?<=[.!?])(?=\\s)")) sb.append(pick.test(piece) ? fn.apply(piece) : piece);
        return sb.toString();
    }

    /**
     * 12차 423, 422, 426: 보고서 "건의", 계획 표의 행("…일정으로 둠", "…계획", "…제안함", "…예정")은 앞날 일인데 날짜가 작성일(date)과 같거나 앞서면
     * 그 행들의 날짜를 같은 간격으로 작성일 다음 평일 뒤로 민다. 상태 칸이 "완료, 확인" 같은 끝난 행과 다른 표의 날짜는 그대로 둔다. 바뀐 것이 없으면 같은 목록
     */
    static List<String> shiftPlanRows(List<String> pages, String date) {
        if (pages == null || date == null || !DateParseService.valid(date)) return pages;
        String earliest = null;
        boolean first = true;
        List<String> header = List.of();
        for (String page : pages) {
            String text = page == null ? "" : page;
            if (first) {
                String[] parts = text.split("\\R\\s*\\R", 2);
                text = parts.length < 2 ? "" : parts[1];
                first = false;
            }
            for (String line : text.split("\\R")) {
                String t = line.strip();
                if (!t.startsWith("|")) { header = List.of(); continue; }
                if (t.matches("\\|[\\s:|-]+\\|?")) continue;
                List<String> cells = cells(t);
                if (header.isEmpty()) { header = cells; continue; }
                int kind = planKind(header, cells);
                if (kind == 0) continue;
                for (String iso : planDates(header, cells, kind)) earliest = min(earliest, iso);
            }
        }
        if (earliest == null || earliest.compareTo(date) > 0) return pages;
        long days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(earliest), weekdayAfter(LocalDate.parse(date).plusDays(1)));
        List<String> out = new ArrayList<>();
        first = true;
        header = List.of();
        for (String page : pages) {
            StringBuilder sb = new StringBuilder();
            String[] lines = (page == null ? "" : page).split("\n", -1);
            boolean inHead = first;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (i > 0) sb.append('\n');
                if (inHead) {
                    if (line.isBlank()) inHead = false;
                    sb.append(line);
                    continue;
                }
                String t = line.strip();
                if (!t.startsWith("|")) { header = List.of(); sb.append(line); continue; }
                if (t.matches("\\|[\\s:|-]+\\|?")) { sb.append(line); continue; }
                List<String> cells = cells(t);
                if (header.isEmpty()) { header = cells; sb.append(line); continue; }
                int kind = planKind(header, cells);
                if (kind == 0) { sb.append(line); continue; }
                List<String> fixed = new ArrayList<>();
                for (int c = 0; c < cells.size(); c++) {
                    boolean dateCell = kind == 1 || (c < header.size() && PLAN_DATE_HEADER.matcher(header.get(c)).find());
                    fixed.add(dateCell ? shiftDates(cells.get(c), days, false) : cells.get(c));
                }
                sb.append("| ").append(String.join(" | ", fixed)).append(" |");
            }
            first = false;
            out.add(sb.toString());
        }
        return out;
    }

    /** 끝난 일 행이 아니고, 한 칸이라도 앞날 끝말(일정, 계획, 제안함, 예정 …)로 끝나는 행 */
    /** 0 계획 행 아님, 1 앞날 끝말 행(행의 모든 날짜를 민다), 2 날짜 머리글 칸 행(그 칸의 날짜만 민다. 다른 칸 날짜는 지난 사건일 수 있다) */
    private static int planKind(List<String> header, List<String> cells) {
        for (int c = 0; c < cells.size() && c < header.size(); c++) {
            if (STATUS_HEADER.matcher(header.get(c)).find() && finishedStatus(cells.get(c))) return 0;
        }
        for (String cell : cells) if (PLAN_ROW_END.matcher(cell.strip()).find()) return 1;
        // 13차: 끝말이 "~의견 작성", "~초안 제출", "~검토에 반영함" 이어도 날짜 머리글(기한, 예정, 일정) 칸에 날짜가 있고
        // 그 행에 과거형 완료 표시(마쳤, 완료함, 입금함)가 없으면 계획 행으로 본다(작성일 이하인지는 shiftPlanRows 가 가른다)
        boolean dateColumn = false;
        for (int c = 0; c < cells.size() && c < header.size(); c++) {
            if (PLAN_DATE_HEADER.matcher(header.get(c)).find() && !dates(cells.get(c)).isEmpty()) dateColumn = true;
        }
        return dateColumn && !PAST_DONE.matcher(String.join(" ", cells)).find() ? 2 : 0;
    }

    /** 이 행에서 계획 날짜로 보는 칸의 날짜들(끝말 행은 모든 칸, 날짜 머리글 행은 그 칸만) */
    private static List<String> planDates(List<String> header, List<String> cells, int kind) {
        List<String> out = new ArrayList<>();
        for (int c = 0; c < cells.size(); c++) {
            if (kind == 2 && !(c < header.size() && PLAN_DATE_HEADER.matcher(header.get(c)).find())) continue;
            out.addAll(dates(cells.get(c)));
        }
        return out;
    }

    /** 13차: 계획 행의 날짜 머리글(상태 머리글은 아님) */
    private static final Pattern PLAN_DATE_HEADER = Pattern.compile("기한|예정|일정|마감|목표일|제출일|시한|건의");
    /** 13차: 그 행이 이미 끝난 일임을 말하는 과거형 완료 표시 */
    private static final Pattern PAST_DONE = Pattern.compile("마쳤|완료함|완료했|입금함|입금했|처리함|처리했|끝냈|발송함|발송했|집행함|집행했");

    /** 13차: 기한 칸 날짜가 작성일에서 이만큼(일) 넘게 벗어나거나 작성일과 다른 연도이면 작성일 다음 평일부터 같은 간격으로 옮긴다 */
    static final int STRAY_DAYS = 120;

    /**
     * 13차 448, 443: 작성일 10-08인데 기한 2026-01-14(9개월 앞), 작성일 12-06인데 기한 2027-01-03. 기한 칸·기한 줄에서 작성일과 다른 연도이거나
     * 120일 넘게 벗어난 날짜는 오류로 보고, 그중 가장 이른 날짜가 작성일 다음 평일이 되게 같은 간격으로 옮긴다. 바뀐 것이 없으면 같은 목록
     */
    static List<String> pullStrayDates(List<String> pages, String anchor) {
        if (pages == null || anchor == null || !DateParseService.valid(anchor)) return pages;
        LocalDate base = LocalDate.parse(anchor);
        java.util.function.Predicate<LocalDate> stray = d -> d.getYear() != base.getYear()
                || Math.abs(java.time.temporal.ChronoUnit.DAYS.between(base, d)) > STRAY_DAYS;
        // 14차: 작성일 앞쪽(지난 쪽)과 뒤쪽(먼 앞날 쪽)의 벗어난 날짜를 따로 옮긴다. 한꺼번에 같은 간격으로 옮기면 앞쪽 날짜를 당길 때
        // 뒤쪽 날짜가 더 멀어진다(14차 필러: 기한 08-10~12와 2027-04-25~05-05가 함께 있었다)
        LocalDate[] firstBefore = new LocalDate[1], firstAfter = new LocalDate[1];
        mapDeadlineText(pages, text -> {
            Matcher m = ISO.matcher(text);
            while (m.find()) {
                LocalDate d = DateParseService.iso(m.group()).orElse(null);
                if (d == null || !stray.test(d)) continue;
                LocalDate[] side = d.isBefore(base) ? firstBefore : firstAfter;
                if (side[0] == null || d.isBefore(side[0])) side[0] = d;
            }
            return text;
        });
        if (firstBefore[0] == null && firstAfter[0] == null) return pages;
        LocalDate target = weekdayAfter(base.plusDays(1));
        long gapBefore = firstBefore[0] == null ? 0 : java.time.temporal.ChronoUnit.DAYS.between(firstBefore[0], target);
        long gapAfter = firstAfter[0] == null ? 0 : java.time.temporal.ChronoUnit.DAYS.between(firstAfter[0], target);
        return mapDeadlineText(pages, text -> ISO.matcher(text).replaceAll(r -> {
            LocalDate d = DateParseService.iso(r.group()).orElse(null);
            if (d == null || !stray.test(d)) return r.group();
            return d.plusDays(d.isBefore(base) ? gapBefore : gapAfter).toString();
        }));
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

    static List<String> dates(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = ISO.matcher(text);
        while (m.find()) if (DateParseService.valid(m.group())) out.add(m.group()); // 2024-02-30 처럼 달력에 없는 날짜는 날짜로 세지 않는다
        Matcher md = MONTH_DAY.matcher(text);
        while (md.find()) {
            DateParseService.of(GenYearService.year(), Integer.parseInt(md.group(1)), Integer.parseInt(md.group(2))).ifPresent(d -> out.add(d.toString()));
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
