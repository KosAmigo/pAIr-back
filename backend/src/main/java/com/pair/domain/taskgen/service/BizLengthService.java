package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BIZ 자료 분량 계획(기준 문서 3장 M6, 5장 필러 분량, 6장 과제별 AI 제한). 모델을 부르지 않는다.
 * 설계도가 정해지면 문서마다 목표 글자 수(본문)를 코드로 정해 작성·관련 적은 자료 단계에 숫자로 준다:
 * 필요한 묶음은 맥락 한도의 55%(품질 게이트 40~70%), 자료 전체는 1.7배(품질 게이트 1.5배), 문서는 종류별 분량 상한의 85% 안,
 * 헷갈리는 자료는 필요한 문서 평균의 1.5배·그 밖의 필러는 2배까지(그래도 모자라면 종류 상한까지 고르게).
 * 종류 상한으로도 맞출 수 없으면 문제 문장을 돌려 설계도를 다시 만들게 한다(2026-12-02 비개발 5개: 필요한 메일이 짧고 필러 분량을 어림으로 정해 M6 를 못 맞춤).
 */
final class BizLengthService {

    private BizLengthService() {}

    /** 목표는 종류 상한의 이 비율까지(모델이 목표보다 길게 써도 상한 검사에 걸리지 않게) */
    static final double KIND_CAP_MARGIN = 0.85;
    /** 첨부 글에 붙는 머리 정보·쪽 머리 어림(문서 하나)에 코드가 끝에 붙이는 기록 표를 더한 값. M6 는 첨부 글로 센다 */
    static final int HEAD_CHARS = 200 + BizRecordTableService.CHARS;
    /** 문서 하나의 최소 목표 */
    static final int MIN_DOC = 1200;
    /** 설계도가 계획한 필요한 묶음이 이 비율(한도 대비)보다 작으면 다시 만든다: 모델이 목표보다 10% 짧게 써도 40% 를 넘게 */
    static final double NEEDED_PLAN_MIN_RATIO = 0.50;
    /** 자료 전체 계획이 이 비율보다 작으면 다시 만든다(품질 게이트 1.5배에 모델이 짧게 쓰는 여유 5%) */
    static final double TOTAL_PLAN_MIN_RATIO = 1.575;
    /** 60분 과제의 자료 전체 계획 하한(모델이 목표보다 짧게 쓰는 만큼의 여유를 더 둔다) */
    static final double LONG_PLAN_MIN_RATIO = 1.72;
    /** 생성 뒤 자료 전체가 품질 게이트(한도 1.5배)보다 한도의 이 비율 이내로 모자라면 필러를 통째 다시 쓰지 않고 여유 있는 문서들에 나눠 덧붙인다(16a 비개발: 부족 24~47% 가 통째 재생성되어 또 짧게 나왔다) */
    static final double SHORT_FIX_RATIO = 0.45;
    /** 종류를 모르는 문서의 상한(보고서·회의록과 같게) */
    private static final int UNKNOWN_KIND_CAP = 6000;

    /** 문서별 목표(본문 글자 수). docs 는 설계도 문서(필요한 것과 배경 문서), fillers 는 관련 적은 자료, neededTotal 은 필요한 묶음 예상(첨부 글 기준) */
    record Plan(Map<String, Integer> docs, Map<String, Integer> fillers, int neededTotal, int total, List<String> problems) {}

    static Plan plan(BlueprintDto bp, int minutes) {
        int ctx = AiLimitsDto.forMinutes(minutes).contextChars();
        List<String> needed = nz(bp.neededFiles());
        Map<String, String> kinds = DocKindService.assign(bp.docs());
        List<BlueprintDto.Doc> neededDocs = nz(bp.docs()).stream().filter(d -> needed.contains(d.path())).toList();
        List<BlueprintDto.Doc> extraDocs = nz(bp.docs()).stream().filter(d -> !needed.contains(d.path())).toList();
        int neededCsv = 0, extraCsv = 0;
        for (var t : nz(bp.tables())) {
            if (needed.contains(t.path())) neededCsv += csvChars(t);
            else extraCsv += csvChars(t);
        }
        List<String> problems = new ArrayList<>();
        // 1. 필요한 문서: 묶음이 한도의 55% 가 되게 CSV·머리 정보를 뺀 나머지를 종류 상한에 비례해 나눈다(짧은 종류인 메일·공문은 덜)
        Map<String, Integer> docs = new LinkedHashMap<>();
        int budget = (int) Math.round(ctx * MaterialGateService.NEEDED_TARGET_RATIO) - neededCsv - HEAD_CHARS * neededDocs.size();
        int capSum = neededDocs.stream().mapToInt(d -> docCap(kinds.get(d.path()))).sum();
        int neededBody = 0;
        for (var d : neededDocs) {
            int cap = docCap(kinds.get(d.path()));
            int t = round100(Math.min(cap, Math.max(MIN_DOC, budget * (double) cap / Math.max(1, capSum))));
            docs.put(d.path(), t);
            neededBody += t;
        }
        int neededTotal = neededBody + HEAD_CHARS * neededDocs.size() + neededCsv;
        if (!neededDocs.isEmpty() && neededTotal < ctx * NEEDED_PLAN_MIN_RATIO) {
            problems.add("필요한 문서의 종류별 분량 상한(" + kindList(neededDocs, kinds) + ")으로는 필요한 묶음이 약 " + neededTotal + "자라 맥락 한도 " + ctx + "자의 "
                    + Math.round(NEEDED_PLAN_MIN_RATIO * 100) + "%(" + (int) Math.ceil(ctx * NEEDED_PLAN_MIN_RATIO) + "자)에 못 미칩니다. 필요한 문서를 보고서·회의록·정산·대조서처럼 긴 종류로 바꾸세요"
                    + "(파일 이름의 종류 말과 docs.role 을 함께, 메일 최대 3500자·공문 4000자는 짧은 종류)");
        }
        int avg = neededDocs.isEmpty() ? 2000 : neededBody / neededDocs.size();
        // 2. 배경 문서(필요하지 않은 설계도 문서)는 필요한 문서 평균만큼
        int extraBody = 0;
        for (var d : extraDocs) {
            int t = round100(Math.min(docCap(kinds.get(d.path())), Math.max(MIN_DOC, avg)));
            docs.put(d.path(), t);
            extraBody += t;
        }
        int fixed = neededTotal + extraBody + HEAD_CHARS * extraDocs.size() + extraCsv;
        Map<String, Integer> fillers = fillerTargets(bp, ctx, fixed, avg);
        int total = fixed + fillerChars(fillers);
        double planMin = planMinRatio(bp, minutes);
        if (!nz(bp.fillers()).isEmpty() && total < ctx * planMin) {
            int room = nz(bp.fillers()).stream().mapToInt(f -> fillerKindCap(bp, f.path(), avg)).max().orElse(3000);
            int more = (int) Math.ceil((ctx * planMin - total) / (double) (room + HEAD_CHARS));
            problems.add("관련 적은 문서를 종류별 분량 상한까지 채워도 자료 전체가 약 " + total + "자라 맥락 한도의 1.5배(" + (int) Math.ceil(ctx * MaterialGateService.TOTAL_MIN_RATIO)
                    + "자)에 여유 있게 닿지 못합니다. 관련 적은 문서(fillers)를 " + more + "개 더 두거나 짧은 종류(메일·공문) 대신 보고서·회의록·정산·대조서로 이름을 지으세요(파일 수 상한 안에서)");
        }
        if (problems.isEmpty() && !nz(bp.fillers()).isEmpty()) {
            String extra = extraFillerProblem(bp, minutes, ctx, fixed, avg, planMin);
            if (extra != null) problems.add(extra);
        }
        return new Plan(docs, fillers, neededTotal, total, problems);
    }

    /** 관련 적은 문서를 계산값(종류 상한까지 채워 계획 하한에 닿는 최소 수)보다 몇 개 더 둘지(6장: 필러 모델이 요청 길이의 절반쯤만 써서 하나 더) */
    static final int EXTRA_FILLERS = 1;

    /**
     * 필러 수가 계산값 + EXTRA_FILLERS 보다 적으면 문제 문장(전체 파일 수 상한 안에서 더 둘 수 있을 때만). 계산값은 목표 글자를 개당 종류 상한(가장 큰 것)으로 나눠 센다.
     * 필러가 늘면 개당 목표는 기존 비율 상한 안에서 다시 나뉘어 합계 목표(1.7배)는 그대로다
     */
    private static String extraFillerProblem(BlueprintDto bp, int minutes, int ctx, int fixed, int avg, double planMin) {
        int room = nz(bp.fillers()).stream().mapToInt(f -> fillerKindCap(bp, f.path(), avg)).max().orElse(3000);
        int calc = (int) Math.ceil((ctx * planMin - fixed) / (double) (room + HEAD_CHARS));
        int want = Math.max(1, calc) + EXTRA_FILLERS;
        java.util.Set<String> files = new java.util.LinkedHashSet<>(nz(bp.neededFiles()));
        nz(bp.docs()).forEach(d -> files.add(d.path()));
        nz(bp.tables()).forEach(t -> files.add(t.path()));
        nz(bp.fillers()).forEach(f -> files.add(f.path()));
        int hi = BlueprintService.materialRange(true, minutes)[3];
        int more = want - nz(bp.fillers()).size();
        if (more <= 0 || files.size() + more > hi) return null;
        return "관련 적은 문서는 계산상 " + Math.max(1, calc) + "개면 한도의 " + planMin + "배에 닿지만 필러 모델이 요청 길이를 다 채우지 못하니 하나 더 둡니다. 관련 적은 문서(fillers)를 "
                + more + "개 더 두세요(전체 파일 " + hi + "개 이하)";
    }

    /**
     * 자료 전체 계획의 하한 비율. 60분(맥락 한도 16000자)은 문서 종류 상한이 빡빡해 모델이 목표보다 12~15% 짧게 쓰면 첫 필러가 1.5배에 닿지 못했다
     * (9차 361, 362: 1.50배, 1.47배로 attempt 와 덧붙이기 호출을 되풀이). 파일 수 상한에 여유가 있으면 이때 계획이 1.72배에 닿도록 필러를 더 두게 한다
     */
    static double planMinRatio(BlueprintDto bp, int minutes) {
        if (minutes <= 50) return TOTAL_PLAN_MIN_RATIO;
        java.util.Set<String> files = new java.util.LinkedHashSet<>(nz(bp.neededFiles()));
        nz(bp.docs()).forEach(d -> files.add(d.path()));
        nz(bp.tables()).forEach(t -> files.add(t.path()));
        nz(bp.fillers()).forEach(f -> files.add(f.path()));
        return files.size() < BlueprintService.materialRange(true, minutes)[3] ? LONG_PLAN_MIN_RATIO : TOTAL_PLAN_MIN_RATIO;
    }

    /**
     * 관련 적은 자료 파일별 목표. fixed 는 관련 적은 자료가 아닌 자료(필요한 묶음·배경 문서·CSV)의 첨부 글자 합계, avg 는 필요한 문서 하나의 평균 본문.
     * 자료 전체가 한도의 1.7배가 되게 남은 분량을 나눈다: 헷갈리는 자료는 평균의 1.5배, 나머지는 2배까지. 그래도 모자라면 종류 상한까지 고르게 늘린다(분량 차이가 가장 작게)
     */
    static Map<String, Integer> fillerTargets(BlueprintDto bp, int ctx, int fixed, int avg) {
        Map<String, Integer> out = new LinkedHashMap<>();
        List<BlueprintDto.Filler> fillers = nz(bp.fillers());
        if (fillers.isEmpty()) return out;
        int rest = (int) Math.ceil(ctx * MaterialGateService.FILLER_TARGET_RATIO) - fixed;
        Map<String, Integer> ratioCap = new LinkedHashMap<>();
        for (var f : fillers) {
            double r = f.confusingFlag() ? MaterialGateService.LIKE_RATIO : MaterialGateService.PLAIN_MAX_RATIO;
            ratioCap.put(f.path(), Math.min(fillerKindCap(bp, f.path(), avg), round100(Math.max(MIN_DOC, avg * r))));
        }
        // 헷갈리는 자료는 비율 상한(필요한 문서와 비슷한 분량)으로 먼저 정하고, 나머지가 남은 분량을 상한까지 나눈다
        int left = rest;
        for (var f : fillers) {
            if (!f.confusingFlag()) continue;
            out.put(f.path(), ratioCap.get(f.path()));
            left -= ratioCap.get(f.path()) + head(f.path());
        }
        fillEvenly(out, fillers.stream().filter(f -> !f.confusingFlag()).toList(), ratioCap, left);
        if (fixed + fillerChars(out) < ctx * MaterialGateService.TOTAL_TARGET_RATIO) { // 비율 상한으로는 모자란다: 종류 상한까지 모두 고르게
            Map<String, Integer> kindCap = new LinkedHashMap<>();
            fillers.forEach(f -> kindCap.put(f.path(), fillerKindCap(bp, f.path(), avg)));
            out.clear();
            fillEvenly(out, fillers, kindCap, rest);
        }
        return out;
    }

    /** files 에 left 글자(머리 정보 포함)를 고르게 나누되 파일마다 cap 을 넘지 않게. 다 못 나누면 cap 까지 */
    private static void fillEvenly(Map<String, Integer> out, List<BlueprintDto.Filler> files, Map<String, Integer> cap, int left) {
        int budget = left;
        for (var f : files) budget -= head(f.path());
        Map<String, Integer> body = new LinkedHashMap<>();
        List<BlueprintDto.Filler> open = new ArrayList<>(files);
        while (!open.isEmpty()) { // 물 채우기: 상한이 몫보다 작은 파일은 상한으로 정하고 나머지를 다시 나눈다
            int share = budget / open.size();
            List<BlueprintDto.Filler> capped = open.stream().filter(f -> cap.get(f.path()) <= share).toList();
            if (capped.isEmpty()) {
                open.forEach(f -> body.put(f.path(), share));
                break;
            }
            for (var f : capped) {
                body.put(f.path(), cap.get(f.path()));
                budget -= cap.get(f.path());
            }
            open.removeAll(capped);
        }
        for (var f : files) {
            int c = cap.get(f.path());
            out.put(f.path(), Math.min(c, round100(Math.max(Math.min(MIN_DOC, c), body.getOrDefault(f.path(), 0)))));
        }
    }

    /** 관련 적은 자료가 차지할 첨부 글자(머리 정보 포함) */
    private static int fillerChars(Map<String, Integer> targets) {
        int n = 0;
        for (var e : targets.entrySet()) n += e.getValue() + head(e.getKey());
        return n;
    }

    private static int head(String path) {
        return path.endsWith(".pdf") ? HEAD_CHARS : 0;
    }

    /** 문서 종류의 목표 상한(본문) */
    static int docCap(String kind) {
        DocKindService.Limit l = DocKindService.limitOf(kind);
        return (int) ((l == null ? UNKNOWN_KIND_CAP : l.chars()) * KIND_CAP_MARGIN);
    }

    /** 관련 적은 자료 하나의 종류 상한: PDF 는 문서 종류 상한, CSV 는 필요한 문서 평균의 2배(CSV 는 짧은 값 표) */
    private static int fillerKindCap(BlueprintDto bp, String path, int avg) {
        if (path.endsWith(".pdf")) return docCap(FillerService.kindOf(bp, path));
        return round100(Math.max(MIN_DOC, avg * MaterialGateService.PLAIN_MAX_RATIO));
    }

    private static String kindList(List<BlueprintDto.Doc> docs, Map<String, String> kinds) {
        List<String> parts = new ArrayList<>();
        for (var d : docs) {
            String kind = kinds.get(d.path());
            DocKindService.Limit l = DocKindService.limitOf(kind);
            parts.add(BizCheckService.titleOf(d.path()) + " = " + (kind == null ? "종류 모름" : kind) + (l == null ? "" : " 최대 " + l.chars() + "자"));
        }
        return String.join(", ", parts);
    }

    /** 표 하나의 CSV 글자 수(머리글+행) */
    static int csvChars(BlueprintDto.Table t) {
        int n = String.join(",", nz(t.columns())).length() + 1;
        for (var r : nz(t.rows())) n += String.join(",", r).length() + 1;
        return n;
    }

    private static int round100(double v) {
        return (int) Math.round(v / 100.0) * 100;
    }
}
