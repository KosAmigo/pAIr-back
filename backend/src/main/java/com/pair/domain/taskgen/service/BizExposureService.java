package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.BlueprintService.nz;
import static com.pair.domain.taskgen.service.GenTextService.blank;
import static com.pair.domain.taskgen.service.GenTextService.shorten;

import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BIZ 답 노출 코드 검사(모델을 부르지 않는다): 계산 절차 문장, 문항과 같은 대상의 확정값, 대안 해석을 못 가르는 과거 기록, 함정 근거 문장 틀 되풀이,
 * 문항끼리 답이 새는 문구. 기준은 좋은_과제_기준 M1·M5·5장 한 단계 추론
 */
final class BizExposureService {

    static final String EXPOSE_CHECK = "문항끼리 답이 새지 않음";
    static final String FRAME_CHECK = "함정 근거 문장 틀이 다양함";

    private BizExposureService() {}

    private static final Pattern PROCEDURE = Pattern.compile("(차감|제외|공제|감액|정리)\\s*(후|한\\s*뒤|한\\s*다음)|조정(을|이)?\\s*마친|집계\\s*축|기준으로\\s*(집계|산출|계산|합산)|(집계|산출|계산|합산)\\s*기준은");

    /** 근거·정의 사실 문장(설명 자리 제외)과 함정 근거, 사례 근거 */
    private static Set<String> sentences(BlueprintDto b) {
        Set<String> out = new LinkedHashSet<>();
        for (var f : nz(b.facts())) if (f.text() != null && !"description".equals(f.place())) out.add(f.text().strip());
        for (var f : nz(b.flaws())) if (!blank(f.evidence())) out.add(f.evidence().strip());
        for (var c : nz(b.cases())) if (!c.judgment() && !blank(c.basis())) out.add(c.basis().strip());
        return out;
    }

    /** 사실 문장이 계산 절차나 집계 기준을 직접 말하는가("판매수수료 차감 후", "조정을 마친", "집계 축은 …", "… 기준으로 집계") */
    static List<String> proceduralProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        for (String s : sentences(b)) {
            Matcher m = PROCEDURE.matcher(s);
            if (m.find()) {
                bad.add("사실 문장이 계산 절차·집계 기준을 직접 말합니다(\"" + m.group().strip() + "\"). 어느 시스템·문서의 값인지만 적고 무엇을 어떤 순서로 빼거나 어떤 축으로 모으는지는 쓰지 마세요"
                        + "(뜻만 쓰고 절차는 쓰지 않는다): " + shorten(s));
            }
        }
        return bad;
    }

    private static final Pattern CONFIRM = Pattern.compile("확정|기재값|표기값|표시액|마감값|마감액|최종값|결과값");
    private static final Pattern PAST = Pattern.compile("지난|전\\s*분기|이전|작년|전년|직전|전월|전\\s*회차|과거");
    /** 확정값 문장과 문항이 같은 대상이라고 볼 겹치는 문항 낱말 수 */
    static final int SAME_TARGET_WORDS = 2;

    /** 문항이 묻는 값(같은 기간·같은 대상)의 확정 결과값을 사실 문장이 그대로 주는가: 규칙 설명 없이도 그 문서 한 장으로 답이 풀린다 */
    static List<String> confirmedValueProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        for (var c : nz(b.cases())) {
            if (c.judgment() || blank(c.ask())) continue;
            Set<String> ask = BizQuestionService.askWords(c.ask());
            for (String s : sentences(b)) {
                if (!CONFIRM.matcher(s).find() || PAST.matcher(s).find() || BizBlueprintService.valueNumbers(s).isEmpty()) continue;
                Set<String> shared = new LinkedHashSet<>(BizQuestionService.askWords(s));
                shared.retainAll(ask);
                if (shared.size() >= SAME_TARGET_WORDS) {
                    bad.add("사실 문장이 사례 " + c.name() + " 이 묻는 값(" + c.ask() + ")과 같은 대상의 확정 결과값을 줍니다(겹치는 말: " + shared + "). 규칙 설명과 함께 두면 한 단계 추론이 사라지니, "
                            + "문항의 기간·대상이 아닌 지난 기간 기록으로 바꾸거나 이 문장을 빼세요: " + shorten(s));
                }
            }
        }
        return bad.stream().distinct().toList();
    }

    /** 대안 해석을 적어야 하는 함정 유형: 경계(B7), 적용 순서(B8), 단수 처리(B11) */
    private static final Set<String> ALT_TYPES = Set.of("B7", "B8", "B11");
    private static final Pattern TYPE_TAG = Pattern.compile("^\\s*\\[?([RB]\\d+)");

    /**
     * 계산 규칙의 대안 해석(합계 올림 대 항목별 올림, 상한 먼저 대 나중, 이상 대 초과, 반올림 대 버림)을 적고, 과거 기록의 값이 정답 해석과 대안 해석에서 달라야 한다.
     * 같으면 응시자가 과거 기록으로 규칙을 가를 수 없어 답이 하나로 안 정해진다
     */
    static List<String> alternativeProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        Set<String> known = new LinkedHashSet<>(BizNumbersService.tableNumbers(b));
        for (var f : nz(b.facts())) if (f.text() != null && !"description".equals(f.place())) known.addAll(BizBlueprintService.valueNumbers(f.text()));
        nz(b.figures()).forEach(x -> known.addAll(BizNumbersService.numbers(x.value())));
        for (var f : nz(b.flaws())) {
            Matcher t = TYPE_TAG.matcher(f.what() == null ? "" : f.what());
            if (!t.find() || !ALT_TYPES.contains(t.group(1))) continue;
            String what = shorten(f.what());
            if (blank(f.altRule()) || blank(f.pastResult()) || blank(f.altPastResult())) {
                bad.add("함정 '" + what + "' 에 대안 해석이 없습니다. altRule(정답 규칙과 갈리는 같은 종류의 다른 규칙: 합계 올림 대 항목별 올림, 상한 먼저 대 나중, 이상 대 초과, 반올림 대 버림), "
                        + "pastResult(과거 기록 사실 문장이 말하는 값), altPastResult(그 과거 기록에 altRule 을 적용했을 때 나오는 값)를 적으세요");
                continue;
            }
            if (sameResult(f.pastResult(), f.altPastResult())) {
                bad.add("함정 '" + what + "' 의 과거 기록 값(" + f.pastResult() + ")이 정답 해석과 대안 해석(" + shorten(f.altRule()) + ")에서 같은 결과입니다. 응시자가 과거 기록으로 규칙을 가를 수 없으니, "
                        + "두 해석에서 값이 갈리는 과거 기록(다른 달·다른 항목 값)으로 바꾸세요");
                continue;
            }
            Set<String> past = BizBlueprintService.valueNumbers(f.pastResult());
            if (!past.isEmpty() && !known.containsAll(past)) {
                bad.add("함정 '" + what + "' 의 pastResult(" + f.pastResult() + ")가 사실 문장·표·figures 어디에도 없습니다. 과거 기록 값은 응시자가 자료에서 볼 수 있어야 합니다");
            }
        }
        return bad;
    }

    private static boolean sameResult(String a, String b) {
        if (GenTextService.norm(a).equals(GenTextService.norm(b))) return true;
        Set<String> x = BizBlueprintService.valueNumbers(a), y = BizBlueprintService.valueNumbers(b);
        return !x.isEmpty() && x.equals(y);
    }

    /** "…확정값 75%.", "…9900000원으로 마감." 같은 명사형 한 줄 틀 */
    private static final Pattern NOUN_FRAME = Pattern.compile("(확정값|확정액|기재값|표기값|표시액|마감값|마감액|합계|확정|마감|결과값)\\s*[0-9][0-9,.]*\\s*[가-힣%]{0,3}(\\s*(으로|로)\\s*(마감|확정))?\\s*[.。]?$"
            + "|[0-9][0-9,.]*\\s*[가-힣%]{0,3}\\s*(으로|로)\\s*(마감|확정)\\s*[.。]?$");
    /** 같은 틀이 이 수 이상 되풀이되면 경고 */
    static final int FRAME_REPEAT = 2;

    /** 함정 근거 문장(결함 근거, 사례 근거) 중 같은 명사형 한 줄 틀이 되풀이되면 경고. 문서 종류별 서술로 흩어야 한다 */
    static GenCheckResultDto frameCheck(BlueprintDto b) {
        Set<String> trap = new LinkedHashSet<>();
        for (var f : nz(b.flaws())) if (!blank(f.evidence())) trap.add(f.evidence().strip());
        for (var c : nz(b.cases())) if (!c.judgment() && !blank(c.basis())) trap.add(c.basis().strip());
        List<String> same = trap.stream().filter(s -> NOUN_FRAME.matcher(s).find()).toList();
        if (same.size() < FRAME_REPEAT) return new GenCheckResultDto(FRAME_CHECK, true, "함정 근거 문장 틀이 되풀이되지 않습니다.", GenCheckResultDto.WARN).withStages("BLUEPRINT");
        return new GenCheckResultDto(FRAME_CHECK, false, "함정·사례 근거 문장 " + same.size() + "개가 \"…확정값 75%.\", \"…로 마감.\" 같은 명사형 한 줄 틀입니다. 문서 종류에 맞게 흩어 쓰세요"
                + "(회의 발언, 메일 문장, 표의 한 행, 정산 메모): " + String.join(" | ", same.stream().map(GenTextService::shorten).toList()), GenCheckResultDto.WARN).withStages("BLUEPRINT");
    }

    /** 설계도 단계: 사례의 구할 값(ask) 문구가 같은 식으로 다른 문항의 답을 알려 주는가(문항 글은 이 문구를 따라 쓴다) */
    static List<String> askProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        for (var c : nz(b.cases())) if (!c.judgment() && !blank(c.ask())) bad.addAll(leaks(b, c.name(), c.ask()));
        return bad.stream().distinct().toList();
    }

    /** 문구(text) 하나가 id 문항의 문구로서 다른 문항의 정답을 알려 주는 곳 */
    private static List<String> leaks(BlueprintDto b, String id, String text) {
        List<String> bad = new ArrayList<>();
        if (blank(text)) return bad;
        for (var t : nz(b.tables())) {
            int cols = nz(t.columns()).size();
            for (int i = 0; i < cols; i++) {
                Set<String> values = new LinkedHashSet<>();
                for (var row : nz(t.rows())) {
                    String v = i < row.size() && row.get(i) != null ? row.get(i).strip() : "";
                    if (v.length() >= 2 && !v.matches(".*\\d.*")) values.add(v);
                }
                List<String> named = values.stream().filter(text::contains).toList();
                if (named.size() < 2 || named.size() >= values.size()) continue;
                for (String missing : values) {
                    if (named.contains(missing)) continue;
                    for (var c : nz(b.cases())) {
                        if (c.name() == null || c.name().equals(id) || c.judgment() || blank(c.expected())) continue;
                        if (c.expected().contains(missing) && EXCLUDED.matcher(c.expected()).find()) {
                            bad.add(id + " 이 " + named + " 만 이름으로 묻고 " + missing + " 을 빼서, " + c.name() + " 의 정답(" + c.expected() + ")이 드러납니다. "
                                    + "묻는 대상 이름 목록에서 대상을 빼지 말고(같은 집합 전체를 묻거나 이름 없이 조건으로 묻는다) 다시 쓰세요");
                        }
                    }
                }
            }
        }
        return bad;
    }

    private static final Pattern EXCLUDED = Pattern.compile("부적격|제외|보류|미달|불가|대상\\s*아님|탈락|미충족|해당\\s*없음|반려|불승인|미지급|아님");

    /**
     * 문항 글이 CSV 의 같은 열에서 일부 대상만 이름으로 묻고(여럿 중 일부), 빠진 대상이 다른 문항의 정답(부적격·제외·보류 …)이면 그 문항 문구가 다른 문항의 답을 알려 준다
     * (community-volunteer-support: 3번이 가람을 빼고 "누리, 다온, 라온 합계"를 물어 5번 "가람 부적격"이 드러남). 통과하면 ok
     */
    static GenCheckResultDto questionCheck(BlueprintDto b, BizQuestionsDto q) {
        List<String> bad = new ArrayList<>();
        for (var qq : q == null ? List.<BizQuestionsDto.Question>of() : nz(q.questions())) {
            if (qq != null) bad.addAll(leaks(b, qq.id(), qq.content()));
        }
        List<String> out = bad.stream().distinct().toList();
        return out.isEmpty() ? new GenCheckResultDto(EXPOSE_CHECK, true, "문항 문구가 다른 문항의 답을 알려 주지 않습니다.").withStages("QUESTIONS")
                : new GenCheckResultDto(EXPOSE_CHECK, false, String.join(" / ", out)).withStages("QUESTIONS");
    }
}
