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
 * 필요한 문서가 관련 적은 문서 중앙값의 {@link #MIN_RATIO} 배보다 낮거나 관련 적은 문서가 지나치게 촘촘하면(상한 {@link #FILLER_HIGH} 배) 경고 지표로만 남긴다.
 * 다시 쓰게 하지 않는다: 밀도는 코드가 붙인 기록 표가 맞춘다. 모델을 부르지 않는다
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

    /**
     * 최종 결과에 남기는 지표(경고만). 숫자 밀도는 코드가 붙인 기록 표(BizRecordTableService)로 맞추므로 문서를 다시 쓰게 하지 않고,
     * 벌어졌을 때 검수자와 다음 배치 확인이 볼 수 있게 남긴다
     */
    static GenCheckResultDto check(BlueprintDto bp, List<BizDraftDto.DocDraft> written, List<BizDraftDto.DocDraft> fillers) {
        Assessment a = assess(bp, written, fillers);
        if (a.ok()) {
            return new GenCheckResultDto(NAME, true, "필요한 문서 숫자 밀도 " + one(a.neededAvg()) + ", 관련 적은 문서 평균 " + one(a.fillerAvg()) + "(1000자당).");
        }
        StringBuilder sb = new StringBuilder("필요한 문서 평균 " + one(a.neededAvg()) + ", 관련 적은 문서 평균 " + one(a.fillerAvg()) + "(1000자당 숫자 글자 수).");
        if (!a.lowNeeded().isEmpty()) sb.append(" 평균의 ").append(MIN_RATIO).append("배 아래인 필요한 문서: ").append(a.lowNeeded()).append('.');
        if (!a.highFillers().isEmpty()) sb.append(" 지나치게 촘촘한 관련 적은 문서: ").append(a.highFillers()).append('.');
        return new GenCheckResultDto(NAME, false, sb.toString(), GenCheckResultDto.WARN);
    }
}
