package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.BlueprintService.nz;

import com.pair.domain.taskgen.dto.BlueprintDto;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 문서 머리의 작성일·보낸 날짜와 회의 시각을 코드가 정한다(모델이 쓰면 모든 문서가 같은 날짜·같은 14:00 이 된다, 기준 M6 겉모양).
 * 날짜는 과제 시나리오가 말하는 기간(설계도 글에 나온 월들) 안에서 문서 종류에 맞게 흩는다: 정산·대조서와 보고서는 앞쪽, 메일과 회의록은 뒤쪽.
 * 필요한 문서끼리만 날짜가 모여 관련 적은 문서와 갈리면 다른 배치(salt)로 다시 정한다. 같은 설계도면 늘 같은 결과다
 */
final class DocDateService {

    private DocDateService() {}

    private static final Pattern MONTH = Pattern.compile("(?<!\\d)(1[0-2]|[1-9])\\s*월");
    private static final List<String> TIMES = List.of("09:30", "10:00", "11:00", "13:30", "14:00", "15:30", "16:00", "17:00");
    private static final int MIN_SPAN_DAYS = 60;
    private static final int FALLBACK_SPAN_DAYS = 120;
    private static final int SALTS = 12;
    private static final int YEAR = Integer.parseInt(DocKindService.DEFAULT_YEAR);

    /** 경로 → yyyy-MM-dd. 문서(docs)와 관련 적은 문서(fillers) 중 PDF 만 */
    static Map<String, String> schedule(BlueprintDto bp) {
        List<String> paths = new ArrayList<>();
        nz(bp.docs()).forEach(d -> paths.add(d.path()));
        nz(bp.fillers()).stream().map(BlueprintDto.Filler::path).filter(p -> p.endsWith(".pdf")).forEach(paths::add);
        if (paths.isEmpty()) return Map.of();
        LocalDate[] window = window(bp);
        Map<String, String> kinds = DocKindService.assign(nz(bp.docs()));
        Map<String, String> best = null;
        for (int salt = 0; salt < SALTS; salt++) {
            Map<String, String> out = assign(paths, kinds, bp, window, salt);
            best = out;
            if (!separable(out, nz(bp.neededFiles()))) break;
        }
        return best;
    }

    /** 이 문서의 회의 시각(일시 줄)과 같은 문서 종류별 시각 */
    static String timeFor(String path) {
        return TIMES.get(Math.floorMod((path + "t").hashCode(), TIMES.size()));
    }

    private static LocalDate[] window(BlueprintDto bp) {
        StringBuilder text = new StringBuilder(String.valueOf(bp.scenario()));
        nz(bp.facts()).forEach(f -> text.append(' ').append(f.text()));
        int min = 13, max = 0;
        Matcher m = MONTH.matcher(text);
        while (m.find()) {
            int mon = Integer.parseInt(m.group(1));
            min = Math.min(min, mon);
            max = Math.max(max, mon);
        }
        LocalDate start, end;
        if (max == 0) {
            int endMonth = 4 + Math.floorMod(String.valueOf(bp.code()).hashCode(), 8);
            end = YearMonth.of(YEAR, endMonth).atEndOfMonth();
            start = end.minusDays(FALLBACK_SPAN_DAYS);
        } else {
            end = YearMonth.of(YEAR, max).atEndOfMonth();
            start = YearMonth.of(YEAR, min).atDay(1);
            if (start.plusDays(MIN_SPAN_DAYS).isAfter(end)) start = end.minusDays(MIN_SPAN_DAYS);
        }
        return new LocalDate[] {start, end};
    }

    private static int rank(String kind) {
        if (kind == null) return 2;
        return switch (kind) {
            case "정산·대조서" -> 0;
            case "보고서" -> 1;
            case "공문" -> 2;
            case "회의록" -> 3;
            default -> 4; // 메일
        };
    }

    private static Map<String, String> assign(List<String> paths, Map<String, String> docKinds, BlueprintDto bp, LocalDate[] w, int salt) {
        List<String> sorted = new ArrayList<>(paths);
        Map<String, Integer> key = new LinkedHashMap<>();
        for (String p : paths) {
            String kind = docKinds.containsKey(p) ? docKinds.get(p) : FillerService.kindOf(bp, p);
            // 종류 순서가 날짜의 큰 틀이고, 같은 종류 안(그리고 salt 가 커질수록 종류 순서 자체)은 경로 해시로 흩는다
            int hash = Math.floorMod((p + salt).hashCode(), 1000);
            // 13차: 필요한 문서끼리는 salt 가 커져도 종류 순서(정산·보고서, 공문, 회의록, 메일)를 지킨다(445 회의록 04-13이 공문 08-21보다 앞, 446 회의록이 봄 장터 안건을 이미 다룸)
            boolean keepOrder = salt < SALTS / 2 || nz(bp.neededFiles()).contains(p);
            key.put(p, keepOrder ? rank(kind) * 1000 + hash : hash);
        }
        sorted.sort(Comparator.comparingInt(key::get));
        long span = java.time.temporal.ChronoUnit.DAYS.between(w[0], w[1]);
        Map<String, String> out = new LinkedHashMap<>();
        int n = sorted.size();
        for (int i = 0; i < n; i++) {
            String p = sorted.get(i);
            double slot = (i + 0.5) / n;
            long jitter = Math.floorMod((p + "j" + salt).hashCode(), Math.max(1, (int) (span / (2L * n)) + 1)) - span / (4L * n);
            LocalDate d = w[0].plusDays(Math.max(0, Math.min(span, Math.round(span * slot) + jitter)));
            while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) d = d.plusDays(1);
            out.put(p, d.toString());
        }
        return out;
    }

    /** 필요한 문서 날짜가 모두 관련 적은 문서 날짜의 바깥(앞 또는 뒤)에 모여 날짜만으로 갈리는가 */
    static boolean separable(Map<String, String> dates, List<String> needed) {
        List<String> n = dates.entrySet().stream().filter(e -> needed.contains(e.getKey())).map(Map.Entry::getValue).sorted().toList();
        List<String> f = dates.entrySet().stream().filter(e -> !needed.contains(e.getKey())).map(Map.Entry::getValue).sorted().toList();
        if (n.size() < 2 || f.size() < 2) return false;
        String lo = n.getFirst(), hi = n.getLast();
        return f.stream().noneMatch(d -> d.compareTo(lo) >= 0 && d.compareTo(hi) <= 0);
    }
}
