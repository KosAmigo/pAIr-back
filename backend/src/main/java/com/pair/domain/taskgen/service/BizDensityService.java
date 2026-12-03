package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.BlueprintService.nz;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.List;

/**
 * 필요한 문서와 관련 적은 문서가 겉모양으로 구별되는지 코드가 잰다(기준 M6, Q2). 숫자 밀도 = 본문 1000자당 숫자 글자 수.
 * 날짜·시각·문서번호는 세지 않고, 관련 적은 문서는 평균이 아니라 중앙값으로 비교한다.
 * 필요한 문서가 관련 적은 문서 중앙값의 {@link #MIN_RATIO} 배보다 낮으면 "숫자 없는 연결 문장만 많은 문서"가 필요한 문서로 읽히니 그 문서만 다시 쓴다.
 * 관련 적은 문서가 필요한 문서보다 지나치게 촘촘해도(상한 {@link #FILLER_HIGH} 배) 그 문서만 다시 쓴다. 모델을 부르지 않는다
 */
final class BizDensityService {

    static final String NAME = "필요한 문서와 관련 적은 문서의 숫자 밀도가 비슷함";
    /** 필요한 문서의 숫자 밀도 하한(관련 적은 문서 평균 대비) */
    static final double MIN_RATIO = 0.6;
    /** 관련 적은 문서 한 개의 숫자 밀도 상한(필요한 문서 평균 대비) */
    static final double FILLER_HIGH = 2.5;
    /** 관련 적은 문서 평균이 이보다 낮으면 비교하지 않는다(둘 다 숫자가 거의 없으면 표지가 되지 않음) */
    static final double MIN_AVG = 15;

    private BizDensityService() {}

    /** lowNeeded: 필요한 문서 중 밀도가 낮은 것의 경로, highFillers: 관련 적은 문서 중 밀도가 지나치게 높은 것의 경로 */
    record Assessment(List<String> lowNeeded, List<String> highFillers, double neededAvg, double fillerAvg) {

        boolean ok() {
            return lowNeeded.isEmpty() && highFillers.isEmpty();
        }
    }

    /** 문서 하나의 숫자 밀도: 본문 글자 1000자당 숫자 글자 수. 날짜·시각·문서번호는 사건 숫자가 아니라 세지 않는다 */
    static double density(BizDraftDto.DocDraft d) {
        StringBuilder sb = new StringBuilder();
        for (String p : nz(d.pages())) sb.append(PdfMarkdownService.plain(p)).append('\n');
        String text = sb.toString().strip();
        if (text.isEmpty()) return 0;
        long digits = BizNumbersService.maskDates(text).chars().filter(Character::isDigit).count();
        return digits * 1000.0 / text.length();
    }

    private static double avg(List<BizDraftDto.DocDraft> docs) {
        return docs.isEmpty() ? 0 : docs.stream().mapToDouble(BizDensityService::density).average().orElse(0);
    }

    /** 중앙값: 관련 적은 문서 한 개가 지나치게 촘촘해도 비교 기준이 끌려 올라가지 않는다 */
    private static double median(List<BizDraftDto.DocDraft> docs) {
        double[] v = docs.stream().mapToDouble(BizDensityService::density).sorted().toArray();
        if (v.length == 0) return 0;
        return v.length % 2 == 1 ? v[v.length / 2] : (v[v.length / 2 - 1] + v[v.length / 2]) / 2;
    }

    /** needed: 설계도 neededFiles 에 든 작성 문서, fillers: 관련 적은 문서(CSV 제외) */
    static Assessment assess(BlueprintDto bp, List<BizDraftDto.DocDraft> written, List<BizDraftDto.DocDraft> fillers) {
        List<BizDraftDto.DocDraft> needed = nz(written).stream().filter(d -> nz(bp.neededFiles()).contains(d.path())).toList();
        double fillerAvg = median(nz(fillers));
        double neededAvg = avg(needed);
        List<String> low = new ArrayList<>();
        List<String> high = new ArrayList<>();
        if (!needed.isEmpty() && nz(fillers).size() >= 1 && fillerAvg >= MIN_AVG) {
            for (var d : needed) if (density(d) < fillerAvg * MIN_RATIO) low.add(d.path());
            double ceiling = FILLER_HIGH * Math.max(neededAvg, MIN_AVG);
            for (var d : nz(fillers)) if (density(d) > ceiling) high.add(d.path());
        }
        return new Assessment(low, high, neededAvg, fillerAvg);
    }

    private static String one(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    /** 작성 단계가 필요한 문서를 다시 쓸 때 주는 말(사실 문장은 그대로, 사건 줄을 늘린다) */
    static String neededFeedback(Assessment a) {
        return "이 문서는 숫자(날짜·건수·번호)가 관련 적은 문서보다 훨씬 적어(1000자당 평균 " + one(a.neededAvg()) + "자, 관련 적은 문서 평균 " + one(a.fillerAvg())
                + "자) 겉모양만으로 필요한 문서로 읽힙니다. \"연결함·협의함·담당함\" 같은 문장으로 분량을 채우지 말고, 날짜·건수·사람·한 일이 든 사건 줄로 다시 쓰세요. "
                + "예: \"2026-03-12 정산 대조표를 재무팀 박OO 과장에게 보내 2026-03-14 회신을 받음.\" 사실 문장은 한 글자도 바꾸지 않고 그대로 두며, 사실 값 말고 새 금액·건수·비율은 만들지 않는다"
                + "(날짜, 번호, 쪽, 담당자 이름은 쓴다). 표 행(날짜 | 담당 | 처리 내용)으로 늘려도 된다.";
    }

    /** 관련 적은 문서를 다시 쓸 때 주는 말(숫자를 줄이고 사건 문장을 넣는다) */
    static String fillerFeedback(Assessment a) {
        return "이 문서는 숫자가 필요한 문서보다 지나치게 많습니다(관련 적은 문서 평균 " + one(a.fillerAvg()) + "자, 필요한 문서 평균 " + one(a.neededAvg())
                + "자, 1000자당). 숫자만 늘어선 표를 줄이고 행 수를 줄이며, 날짜와 사람이 든 문장 위주로 쓰되 분량은 지킵니다.";
    }

    /** 최종 결과에 남기는 검사(경고): 한 번 고쳐 쓴 뒤에도 남으면 검수자가 본다 */
    static GenCheckResultDto check(BlueprintDto bp, List<BizDraftDto.DocDraft> written, List<BizDraftDto.DocDraft> fillers) {
        Assessment a = assess(bp, written, fillers);
        if (a.ok()) {
            return new GenCheckResultDto(NAME, true, "필요한 문서 숫자 밀도 " + one(a.neededAvg()) + ", 관련 적은 문서 평균 " + one(a.fillerAvg()) + "(1000자당).");
        }
        StringBuilder sb = new StringBuilder("고쳐 쓴 뒤에도 남음: 필요한 문서 평균 " + one(a.neededAvg()) + ", 관련 적은 문서 평균 " + one(a.fillerAvg()) + "(1000자당 숫자 글자 수).");
        if (!a.lowNeeded().isEmpty()) sb.append(" 평균의 ").append(MIN_RATIO).append("배 아래인 필요한 문서: ").append(a.lowNeeded()).append('.');
        if (!a.highFillers().isEmpty()) sb.append(" 지나치게 촘촘한 관련 적은 문서: ").append(a.highFillers()).append('.');
        // 필요한 문서가 모자라면 M6 를 깨므로 실패(그 문서만 다시 쓴다). 관련 적은 쪽이 촘촘한 것만 남으면 경고
        if (a.lowNeeded().isEmpty()) return new GenCheckResultDto(NAME, false, sb.toString(), GenCheckResultDto.WARN).withStages("FILLER");
        return new GenCheckResultDto(NAME, false, sb.toString()).withStages("WRITING");
    }
}
