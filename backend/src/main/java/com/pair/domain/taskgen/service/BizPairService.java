package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenCheckService.ok;
import static com.pair.domain.taskgen.service.GenCheckService.warnResult;
import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 6차 비개발 검토(2026-12-04)에서 나온 문항 쌍, 보기 근거 검사. 모두 경고(WARN)로만 낸다. 모델을 부르지 않는다.
 * 기준: 좋은_과제_기준.md M2(오답 보기는 흔한 오답에서 나온다), M5(문항끼리 답이 새지 않는다)
 */
final class BizPairService {

    static final String PAIR_CONVERT = "같은 함정 문항끼리 서로 환산되지 않음";
    static final String CHOICE_ORIGIN = "객관식 오답 보기에 근거가 있음";

    private BizPairService() {}

    /** 이 값 미만의 수는 우연히 맞기 쉬워 환산·근거 판단에 쓰지 않는다 */
    private static final double MIN_VALUE = 100;
    private static final double EPS = 0.01;

    /** 문항의 정답 값: 단답은 인정 답안, 객관식은 정답 보기 속 첫 숫자. 없으면 null */
    private static Double correctValue(BizDraftDto.QuestionDraft q) {
        if (q.type() == BizDraftDto.Type.SHORT) return q.accepted().isEmpty() ? null : BizTableService.num(q.accepted().getFirst());
        for (var c : q.choices()) {
            if (!c.correct()) continue;
            List<Double> n = BizCheckService.numbersIn(c.content());
            return n.isEmpty() ? null : n.getFirst();
        }
        return null;
    }

    /** 함정에서 나온 문항인가: 설계도가 가리킨 문항, 흔한 오답이 있는 단답, 함정 값이 보기에 든 객관식 */
    private static boolean fromTrap(BizDraftDto d, int i, Set<Integer> caught, List<Double> trapValues) {
        var q = d.questions().get(i);
        if (caught.contains(i + 1)) return true;
        if (q.type() == BizDraftDto.Type.SHORT) return !nz(q.commonWrongAnswers()).isEmpty();
        return q.choices().stream().filter(c -> !c.correct()).anyMatch(c -> BizCheckService.numbersIn(c.content()).stream()
                .anyMatch(n -> n >= 10 && trapValues.stream().anyMatch(t -> BizCheckService.close(n, t))));
    }

    /** 문서 글 속 숫자 */
    private static List<Double> docNumbers(BizDraftDto d) {
        List<Double> out = new ArrayList<>();
        for (var doc : nz(d.documents())) for (String p : nz(doc.pages())) out.addAll(BizCheckService.numbersIn(PdfMarkdownService.plain(p)));
        return out;
    }

    /**
     * 같은 함정에서 나온 두 문항의 정답이 문서에 적힌 값 하나(예산, 목표)로 서로 환산되는가(a + b = 값, 또는 a - b = 값).
     * 예: 잔여 100,000과 지급 합계 1,000,000이 예산 1,100,000으로 환산된다. 한 문항이 틀리면 다른 문항도 틀리고, 보기가 합계를 역산하게 해 변별이 1개분으로 준다
     */
    static GenCheckResultDto convertiblePairs(BizDraftDto d) {
        Set<Integer> caught = BizCheckService.trapQuestionNumbers(d);
        List<Double> trapValues = BizCheckService.trapValues(d);
        List<Double> docs = docNumbers(d).stream().filter(n -> n >= MIN_VALUE).distinct().toList();
        List<String> bad = new ArrayList<>();
        int n = d.questions().size();
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                Double a = correctValue(d.questions().get(i)), b = correctValue(d.questions().get(j));
                if (a == null || b == null || a < MIN_VALUE && b < MIN_VALUE) continue;
                if (!fromTrap(d, i, caught, trapValues) || !fromTrap(d, j, caught, trapValues)) continue;
                for (double c : docs) {
                    if (Math.abs(a + b - c) <= EPS || Math.abs(Math.abs(a - b) - c) <= EPS) {
                        bad.add("Q" + (i + 1) + " 와 Q" + (j + 1) + " 의 정답(" + BizNumbersService.trim(a) + ", " + BizNumbersService.trim(b) + ")이 문서 값 " + BizNumbersService.trim(c) + " 으로 서로 환산됩니다");
                        break;
                    }
                }
            }
        }
        return bad.isEmpty() ? ok("같은 함정 문항끼리 문서 값 하나로 서로 환산되지 않습니다.")
                : warnResult(String.join(" / ", bad) + ". 같은 함정 문항 중 하나는 다른 계산(다른 열, 다른 대상)을 묻게 바꾸세요. 한 문항이 틀리면 다른 문항도 틀려 변별이 1개분이고 보기가 답을 역산하게 합니다.");
    }

    /** 객관식 오답 보기 값이 설명되는 값: 함정 값, 다른 문항의 정답, 자료 속 수, 자료 수 둘의 합·차·곱·몫, CSV 열 합계 */
    private static List<Double> explained(BizDraftDto d, BizTableService tables) {
        List<Double> base = new ArrayList<>(docNumbers(d));
        // 열 합계에서 한 행 값을 뺀 수(12차 425: 예정인원 합 70에서 한 모임 14명을 뺀 56명 x 단가 1500 = 84000)
        List<Double> sumMinusCell = new ArrayList<>();
        for (var rows : tables.all().values()) {
            if (rows.isEmpty()) continue;
            int cols = rows.getFirst().size();
            double[] sum = new double[cols];
            List<List<Double>> cells = new ArrayList<>();
            for (int c = 0; c < cols; c++) cells.add(new ArrayList<>());
            for (var row : rows.subList(1, rows.size())) {
                for (int c = 0; c < cols && c < row.size(); c++) {
                    Double v = BizTableService.num(row.get(c));
                    if (v != null) {
                        base.add(v);
                        sum[c] += v;
                        cells.get(c).add(v);
                    }
                }
            }
            for (int c = 0; c < cols; c++) {
                if (sum[c] == 0) continue;
                base.add(sum[c]);
                for (double v : cells.get(c)) if (sum[c] - v > 0) sumMinusCell.add(sum[c] - v);
            }
        }
        for (var q : d.questions()) {
            Double v = correctValue(q);
            if (v != null) base.add(v);
        }
        base.addAll(BizCheckService.trapValues(d));
        List<Double> pool = base.stream().filter(x -> x > 0).distinct().toList();
        List<Double> all = new ArrayList<>(pool);
        for (double x : pool) {
            for (double y : pool) {
                all.add(x + y);
                all.add(Math.abs(x - y));
                all.add(x * y);
                if (y != 0) all.add(x / y);
            }
            for (double diff : sumMinusCell) all.add(x * diff);
        }
        return all;
    }

    /**
     * 객관식 오답 보기의 숫자가 자료·함정 값·흔한 오답에서 나오는지 본다(M2). 어디서도 설명되지 않는 값은 근거 없는 보기라
     * 응시자가 정답과 비교해 소거하기 쉽다. 설명이 안 되는 보기가 있는 문항을 알린다
     */
    static GenCheckResultDto choiceOrigin(BizDraftDto d, BizTableService tables) {
        List<Double> known = explained(d, tables);
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < d.questions().size(); i++) {
            var q = d.questions().get(i);
            if (q.type() != BizDraftDto.Type.SINGLE) continue;
            List<String> lost = new ArrayList<>();
            for (var c : q.choices()) {
                if (c.correct()) continue;
                List<Double> nums = BizCheckService.numbersIn(c.content()).stream().filter(x -> x >= MIN_VALUE).toList();
                if (nums.isEmpty()) continue;
                if (nums.stream().noneMatch(x -> known.stream().anyMatch(k -> BizCheckService.close(x, k)))) lost.add(c.content());
            }
            if (!lost.isEmpty()) bad.add("Q" + (i + 1) + " 의 보기 " + lost.stream().map(GenTextService::shorten).toList());
        }
        return bad.isEmpty() ? ok("객관식 오답 보기의 값이 자료나 함정 값에서 나옵니다.")
                : warnResult(String.join(" / ", bad) + " 가 자료 숫자, 함정 값, 다른 문항의 정답, 열 합계의 사칙 조합 어디에서도 나오지 않습니다. 흔한 오답(다른 규칙으로 계산한 값)에서 나온 보기로 바꾸고 설계도의 오답 이유를 확인하세요.");
    }
}
