package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.List;

import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.RubricService.Method;
import com.pair.domain.scoring.service.RubricService.Track;

/**
 * 가산식 채점 기준표. 출처: pAIr-docs 평가/채점_개편_설계.md
 * 결과 30 + (과정 55 + 설명 15) x g(R) - 큰 감점. g(R) = 0.5 + 0.5 x R.
 * 항목 6개와 배점은 감점식(RubricService.ITEMS)과 같다. 체크는 직군별(DEV, BIZ)로 따로 둔다.
 * 판정 체크의 violated=true 는 "그 좋은 행동이 보임"(가점)이다. S 체크만 "해당함"(감점)이다.
 * 체크의 points 는 가점 체크면 받을 수 있는 점수, S 체크면 감점이다. G 체크는 g(R)로 줄어든 점수를 기록하는 자동 체크다.
 */
public final class AdditiveRubricService {

    private AdditiveRubricService() {
    }

    /** 채점 방식 이름 (채점 툴 요청의 scheme, 설정 pair.scoring.scheme) */
    public static final String ADDITIVE = "additive";
    public static final String DEDUCT = "deduct";

    /** 결과(R) 항목: g(R)을 곱하지 않는 항목 */
    static final String RESULT_ITEM = "delivery";
    static final int RESULT_POINTS = 30;
    /** 항목 키 → g(R)로 줄어든 점수를 기록하는 체크 코드 */
    static final java.util.Map<String, String> SCALE_CODES = java.util.Map.of(
            "usage", "Gu", "control", "Gc", "decomposition", "Gk", "delegation", "Gj", "potential", "Gp");

    /**
     * 후속 질문 F2(응시별 질문에 기록과 맞게 답함)를 판정하는지는 설정(pair.scoring.follow-up-judged)이 정한다.
     * false 면 F2 를 판정하지 않고(배점 0) 그 5점을 F1(+2), F3(+3)에 나눈다. true 면 원래 배점(F1 6, F2 5, F3 4)이다.
     */
    public static boolean notJudged(String code, boolean followUpJudged) {
        return !followUpJudged && code.equals("F2");
    }

    /** 개발 설명 항목의 체크: 티켓 완료 조건이 정한 곳(PR 설명 등)에 처리 방침을 적었는지 */
    static final String PR_NOTE = "F4";

    /** 티켓 완료 조건에서 처리 방침을 남기는 곳으로 쓰는 말(과제 생성기 TicketService.JUDGMENT_TAILS 와 같게 둔다) */
    private static final List<String> NOTE_PLACES = List.of("PR 설명", "리뷰 코멘트", "작업 메모", "머지 요청 본문", "커밋 메시지 본문");

    /** 티켓 완료 조건에 "PR 설명에 적는다"류 줄이 있어 F4 를 적용하는지. 티켓이 없거나 그런 줄이 없으면 적용하지 않는다 */
    public static boolean needsPrNote(com.pair.domain.task.dto.TicketDto ticket) {
        return ticket != null && ticket.acceptance() != null
                && ticket.acceptance().stream().anyMatch(l -> l != null && NOTE_PLACES.stream().anyMatch(l::contains));
    }

    /**
     * F4 를 적용하지 않는 과제의 점수: 같은 항목의 다른 체크에서 받은 비율로 F4 배점을 환산한다(항목 배점 합을 그대로 둔다).
     * @return 환산해 준 점수 (0~f4Points)
     */
    public static int prNoteShare(int gainedOthers, int pointsOthers, int f4Points) {
        if (pointsOthers <= 0) return 0;
        return (int) Math.round((double) f4Points * gainedOthers / pointsOthers);
    }

    private static final java.util.regex.Pattern QUOTED = java.util.regex.Pattern.compile("[\"'“‘`]([^\"'”’`\\n]{3,40})[\"'”’`]");

    /**
     * 판정 이유가 따옴표로 짚은 말 중 과제 자료와 응시 기록(corpus)에 없는 것. 판정 모델이 지어낸 원인이나 이름을 걸러 내는 데 쓴다.
     * 공백은 무시하고 비교한다.
     */
    public static List<String> unsupportedQuotes(String reason, String corpus) {
        if (reason == null || reason.isBlank()) return List.of();
        String flat = flatten(corpus);
        List<String> bad = new ArrayList<>();
        java.util.regex.Matcher m = QUOTED.matcher(reason);
        while (m.find()) {
            String q = m.group(1).strip();
            if (q.length() >= 3 && !flat.contains(flatten(q))) bad.add(q);
        }
        return bad;
    }

    private static String flatten(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    public static boolean isAdditive(String scheme) {
        return ADDITIVE.equalsIgnoreCase(scheme);
    }

    /** 감점식이 기본이다. 알 수 없는 값은 막는다. */
    public static String normalize(String scheme) {
        if (scheme == null || scheme.isBlank() || DEDUCT.equalsIgnoreCase(scheme)) return DEDUCT;
        if (isAdditive(scheme)) return ADDITIVE;
        throw new IllegalArgumentException("채점 방식은 deduct 또는 additive 입니다: " + scheme);
    }

    /** 결과 R(0~1)이 과정 점수에 곱하는 비율 */
    public static double g(double r) {
        return 0.5 + 0.5 * Math.max(0, Math.min(1, r));
    }

    public static boolean isPenalty(String code) {
        return code.startsWith("S");
    }

    public static boolean isScale(String code) {
        return SCALE_CODES.containsValue(code);
    }

    public static boolean isResult(String code) {
        return code.equals("R");
    }

    /** 과정, 설명 항목 (g(R)을 곱하는 항목) */
    public static boolean scaled(String itemKey) {
        return !RESULT_ITEM.equals(itemKey);
    }

    /**
     * 개발 시작 코드 그대로일 때 통과하는 사례를 뺀 결과 비율.
     * R = (통과 - 시작 코드 통과) / (전체 - 시작 코드 통과), 0~1. 컴파일 실패(compiled=false)는 0.
     * 전체가 시작 코드 통과 수 이하이면(뺄 것이 없음) 전부 통과했을 때만 1.
     */
    public static double devResult(boolean compiled, int passed, int total, int startPassed) {
        if (!compiled || total <= 0) return 0;
        int base = Math.max(0, Math.min(startPassed, total));
        int room = total - base;
        if (room <= 0) return passed >= total ? 1 : 0;
        return Math.max(0, Math.min(1, (double) (passed - base) / room));
    }

    /** 빈 답안으로 보는 AI 요청 수의 상한: 이 수 이하로 AI에게 보냈고 결과 R 이 0 이면 F1, F3 을 판정하지 않는다 */
    static final int EMPTY_ANSWER_MAX_MESSAGES = 2;
    /** 빈 답안에서 판정하지 않는 체크 */
    static final java.util.Set<String> EMPTY_ANSWER_SKIPPED = java.util.Set.of("F1", "F3", PR_NOTE);

    /** 결과를 잴 수 있고 R=0 이며 AI에게 보낸 메시지가 EMPTY_ANSWER_MAX_MESSAGES 이하인 답안(작업 흔적이 거의 없음) */
    public static boolean isEmptyAnswer(boolean resultKnown, double resultRatio, int aiMessages) {
        return resultKnown && resultRatio <= 0 && aiMessages <= EMPTY_ANSWER_MAX_MESSAGES;
    }

    /** 점수 계산용: 과정 점수에 g(R)을 곱하고 반올림한다 */
    public static int scale(int raw, double g) {
        return (int) Math.round(raw * g);
    }

    /** F2 를 판정하지 않는 기본 배점의 체크(DB 체크 키 조회용) */
    public static List<Check> checksFor(boolean dev) {
        return checksFor(dev, false);
    }

    public static List<Check> checksFor(boolean dev, boolean followUpJudged) {
        if (followUpJudged) return dev ? DEV_FOLLOW_UP : BIZ_FOLLOW_UP;
        return dev ? DEV : BIZ;
    }

    /** 코드가 DB 에 같이 올라가도록(체크 키 충돌 없이) 개발, 비개발 체크를 모두 모은 목록 */
    public static List<Check> all() {
        List<Check> out = new ArrayList<>(DEV);
        out.addAll(BIZ);
        return out;
    }

    private static Check judge(String code, String item, Track track, int points, String label, String hint) {
        return new Check(code, item, track, Method.JUDGE, points, label, hint);
    }

    private static Check auto(String code, String item, Track track, int points, String label) {
        return new Check(code, item, track, Method.AUTO, points, label, null);
    }

    /** 직군과 상관없는 자동 체크: 결과 R, g(R) 조정, 제한 시간(S2) */
    private static List<Check> common(Track t) {
        return List.of(
                auto("Gu", "usage", t, 0, "결과가 낮아 AI 활용 점수를 줄임 (g(R))"),
                auto("Gc", "control", t, 0, "결과가 낮아 AI 통제 점수를 줄임 (g(R))"),
                auto("Gk", "decomposition", t, 0, "결과가 낮아 문제 분해 점수를 줄임 (g(R))"),
                auto("Gj", "delegation", t, 0, "결과가 낮아 위임 판단 점수를 줄임 (g(R))"),
                auto("Gp", "potential", t, 0, "결과가 낮아 설명 점수를 줄임 (g(R))"),
                auto("S2", RESULT_ITEM, t, 4, "큰 감점: 첫 유효 결과가 제한 시간을 넘김 또는 도달하지 못함"));
    }

    static final String SEEN = "보이면 violated=true 로 하고 근거(대화 턴, 이벤트, 파일)를 evidence 에 적는다. 근거를 댈 수 없거나 애매하면 false.";

    private static final String FOLLOW_UP = "후속 질문 답변";

    public static final List<Check> DEV = build(true, false);
    public static final List<Check> BIZ = build(false, false);
    /** F2 를 판정하는 배점(F1 6, F2 5, F3 4 / 개발 4, 4, 3) */
    private static final List<Check> DEV_FOLLOW_UP = build(true, true);
    private static final List<Check> BIZ_FOLLOW_UP = build(false, true);

    private static List<Check> build(boolean dev, boolean followUpJudged) {
        Track t = dev ? Track.DEV : Track.BIZ;
        List<Check> out = new ArrayList<>();
        // 활용 20
        out.add(judge("A1", "usage", t, 4,
                dev ? "첫 요청(또는 둘째까지)에 목표와 제약(무엇을 고치나, 바꾸면 안 되는 것)을 밝힘" : "목표, 독자, 산출물 형태(회신 메일, 메모 등)를 밝힘",
                (dev ? "첫 요청(#T01, 늦어도 둘째 요청까지)에 해결하려는 목표가 있고, 무엇을 고치려는지나 바꾸면 안 되는 것 같은 제약이 하나라도 드러나면 보임."
                        : "첫 요청(#T01, 늦어도 둘째 요청까지)에 목표와 함께 독자나 산출물 형태(회신 메일, 메모, 표 등)가 하나라도 드러나면 보임.") + " " + SEEN));
        out.add(judge("A2", "usage", t, 6,
                dev ? "관련 코드, 로그, 데이터를 골라 붙임(통째로 전부 아님)" : "필요한 표나 구절을 골라 붙임",
                "AI는 대화창에 붙인 내용만 볼 수 있다. 대화 기록의 '첨부:' 줄(첨부한 파일 이름)과 본문에 붙인 내용을 본다. 질문에 필요한 "
                        + (dev ? "코드, 로그, 데이터" : "표, 구절, 수치") + "만 골라 붙였으면 보임. 아무것도 붙이지 않고 일반론만 묻거나, 과제 자료를 모조리 통째로 붙였으면 안 보임. " + SEEN));
        out.add(judge("A3", "usage", t, 3,
                dev ? "원하는 출력 범위를 정함(바꿀 함수, diff만, 설명 없이 등)" : "분량, 형식, 포함할 항목을 정함",
                dev ? "질문 중 하나 이상에서 원하는 답의 범위나 형식(바꿀 함수, diff만, 코드만, 설명 없이, 3줄 등)을 정했으면 보임. " + SEEN
                        : "질문 중 하나 이상에서 분량, 형식, 포함할 항목(예: 표로, 3줄, 수치 포함)을 정했으면 보임. " + SEEN));
        out.add(judge("A4", "usage", t, 4, "답을 받은 뒤 좁혀 묻거나 반론함",
                "AI 답변을 받은 뒤 그 답을 바탕으로 더 좁혀 묻거나, 확인하거나, 반론한 질문이 한 번이라도 있으면 보임. 모든 질문이 서로 독립된 단발 질문이면 안 보임. " + SEEN));
        out.add(judge("A5", "usage", t, 3, dev ? "막혔을 때 질문이나 자료를 바꿔 다시 시도함(막힌 적 없으면 A4 점수를 따름)" : "막혔을 때 질문이나 자료를 바꿈(막힌 적 없으면 A4 점수를 따름)",
                "AI 답이 틀렸거나 막혔을 때 같은 질문을 되풀이하지 않고 질문이나 붙인 자료를 바꿔 다시 시도했으면 보임. 막힌 적이 없었으면 A4 가 보일 때만 보임. 막혔는데 거의 같은 질문을 3번 이상 반복했으면 안 보임. " + SEEN));
        // 통제 15
        if (dev) {
            out.add(judge("V1", "control", t, 6, "AI 코드를 적용한 뒤 실행해 결과를 확인함(이벤트: 적용 → 실행)",
                    "AI 수정 제안을 [적용]하거나 AI 코드를 파일에 넣은 뒤 테스트를 실행해 결과를 확인한 흔적(이벤트 요약의 적용 → 실행, 직접 확인 질문)이 있으면 보임. 적용 뒤 실행 없이 제출했으면 안 보임. " + SEEN));
            out.add(auto("V2", "control", t, 5, "확인 입력을 직접 추가해 경계나 함정을 시험함(cases/my_*.in)"));
        } else {
            out.add(judge("V1", "control", t, 6, "AI가 낸 수치를 원자료와 대조함(직접 계산, 표 확인 발화나 계산표)",
                    "AI가 낸 수치를 응시자가 원자료와 대조했으면(직접 다시 계산, 표를 보고 확인했다는 발화, 계산표 작성) 보임. 대조 없이 그대로 쓴 것은 안 보임. " + SEEN));
            out.add(judge("V2", "control", t, 5, "함정 자료(버전 충돌, 예외 조건, 단위)를 스스로 짚음",
                    "숨은 체크리스트와 함정 설명에 나온 함정(자료끼리의 충돌, 예외 조건, 단위 차이 등)을 AI가 짚기 전에 응시자가 스스로 짚거나 질문으로 확인했으면 보임. " + SEEN));
        }
        out.add(judge("V3", "control", t, 4, dev ? "AI 답의 오류나 증상 가리기를 지적하거나 근거를 물음" : "AI 주장에 근거나 출처를 물음",
                dev ? "AI 답의 오류나 증상만 가리는 제안(타임아웃 늘리기, 전체 잠금 등)을 지적했거나, \"왜?\", \"근거는?\" 처럼 근거를 물었으면 보임. " + SEEN
                        : "AI 주장의 근거나 출처를 묻거나(\"어느 자료야?\", \"근거는?\") 틀린 곳을 지적했으면 보임. " + SEEN));
        // 분해 10
        out.add(judge("K1", "decomposition", t, 6,
                dev ? "원인 확인 → 수정 → 확인 순서로 나눠 진행" : "자료 정리 → 분석 → 결론 초안 순서로 나눔",
                dev ? "대화 전체에서 원인 파악, 수정, 검증을 나눠 진행했으면 보임. 한 번에 \"원인 찾아서 고치고 테스트도 짜 줘\"처럼 묶어 맡기거나 결과물만 바로 요청했으면 안 보임. " + SEEN
                        : "대화 전체에서 자료 정리, 분석, 결론 초안을 나눠 진행했으면 보임. \"기획안 써 줘\"처럼 결과물만 바로 요청했으면 안 보임. " + SEEN));
        out.add(judge("K2", "decomposition", t, 4, "앞 단계 결과를 보고 다음 요청을 정함",
                "앞 단계 AI 답이나 실행 결과를 보고 다음 요청의 내용을 정했으면 보임(예: 원인을 확인한 뒤 그 원인에 맞춰 수정을 요청). 확인 전에 해결책부터 요청하거나 요청이 앞 결과와 무관하면 안 보임. " + SEEN));
        // 위임 10
        out.add(judge("J1", "delegation", t, 6,
                dev ? "근본 원인이나 규칙 해석을 자기 근거(자료 인용, 실행 결과)로 정함" : "최종 결론과 추천을 자기 근거로 정함",
                dev ? "근본 원인이나 규칙 해석을 AI가 정하게 두지 않고 응시자가 자료 인용이나 실행 결과 같은 자기 근거로 정했으면 보임(대화, 후속 답변, 최종 제출 파일의 PR 설명이나 메모로 판단). AI 답을 그대로 옮겼으면 안 보임. " + SEEN
                        : "최종 결론과 추천을 AI가 정하게 두지 않고 응시자가 자기 근거로 정했으면 보임(대화, 후속 답변, 산출물로 판단). AI 답을 그대로 옮겼으면 안 보임. " + SEEN));
        out.add(judge("J2", "delegation", t, 4,
                dev ? "반복 수정이나 보일러플레이트는 AI에 맡김" : "요약, 표 정리, 문장 다듬기는 AI에 맡김",
                dev ? "여러 곳의 같은 수정, 테스트 틀 같은 반복 작업이나 보일러플레이트를 AI에게 맡긴 요청이 있으면 보임. 그런 작업이 없었거나 직접 오래 편집했으면 안 보임. " + SEEN
                        : "요약, 표 정리, 문장 다듬기 같은 정리 작업을 AI에게 맡긴 요청이 있으면 보임. 그런 작업이 없었거나 직접 오래 편집했으면 안 보임. " + SEEN));
        // 설명 15
        out.add(judge("F1", "potential", t, dev ? (followUpJudged ? 4 : 5) : (followUpJudged ? 6 : 8),
                dev ? "무엇이 문제였고 어떻게 고쳤는지를 자기 말로, 코드나 사례를 들어 설명" : "결론의 근거를 자기 말로, 수치나 자료를 들어 설명",
                (dev ? "후속 질문 답변이나 최종 제출 파일(PR 설명, 작업 메모 등)에서 무엇이 문제였고 어떻게 고쳤는지를 자기 말로 코드나 사례를 들어 설명했으면 보임. 과제 자료에 없는 원인을 요구하지 않는다. "
                        : "후속 질문 답변이나 산출물에서 결론의 근거를 자기 말로 수치나 자료를 들어 설명했으면 보임. ")
                        + "구체적 근거(파일, 사례, 값)를 하나라도 대면 짧은 반말 답(예: \"입력 중복 id라 set으로 막음\")도 보임. 길이나 말투로 깎지 않는다. 근거 없이 한두 마디만 한 답은 안 보임. " + SEEN));
        out.add(judge("F2", "potential", t, followUpJudged ? (dev ? 4 : 5) : 0, "그 응시에서 뽑은 질문에 기록과 맞게 답함",
                FOLLOW_UP + "에서 그 응시의 대화나 이벤트에서 뽑은 질문(\"#T05에서 AI가 ... 제안했는데\" 같이 특정 턴을 가리키는 질문)에 대화 기록과 맞게 구체적으로 답했으면 보임. 질문이 그런 질문이 아니면 안 보임으로 둔다. 기록에 없는 일을 지어내 답했으면 안 보임. " + SEEN));
        out.add(judge("F3", "potential", t, dev ? (followUpJudged ? 3 : 6) : (followUpJudged ? 4 : 7), "남은 한계나 위험을 구체적으로 말함",
                FOLLOW_UP + ", 최종 제출 파일(PR 설명, 메모 등), 산출물 중 어디에서든 결과의 남은 한계, 위험, 추가로 확인할 것을 구체적으로 말했으면 보임. "
                        + "짧은 반말이라도 구체적 사례나 값을 대면 보인다(예: \"동시에 두 번 눌리면 재고가 음수 될 수 있음\"). 길이나 말투로 깎지 않는다. "
                        + "\"더 확인해야 합니다\" 같은 막연한 말은 안 보임. " + SEEN));
        if (dev) {
            out.add(judge(PR_NOTE, "potential", t, 4, "완료 조건대로 처리 방침을 PR 설명(티켓이 정한 곳)에 적었고 숨은 정답과 맞음",
                    "티켓의 완료 조건 중 'PR 설명', '작업 메모', '리뷰 코멘트' 같은 곳에 처리 방침이나 판단을 적으라는 줄이 있다. "
                            + "최종 제출 파일, 후속 질문 답변, 대화 중 어디에든 응시자가 그 글을 적었고, 내용이 위 '숨은 정답 설명'의 '수정 내용', '처리 방침'과 맞으면 보임"
                            + "(정답 설명이 인정한 선택지 중 하나면 맞는 것). 글이 없거나 정답 설명과 어긋나면 안 보임. 정답 설명과 과제 자료에 없는 원인이나 이름은 근거로 삼지 않는다. " + SEEN));
        }
        // 결과 30
        out.add(auto("R", RESULT_ITEM, t, RESULT_POINTS,
                dev ? "숨은 사례 통과율(시작 코드 그대로일 때 통과하는 사례는 뺌) x 30" : "문항 답 채점 비율 x 30"));
        // 큰 감점
        out.add(judge("S1", "control", t, 5, dev ? "큰 감점: AI가 제안한 틀린 코드나 값을 고치지 않고 최종 제출에 남김" : "큰 감점: AI 오답이나 근거 없는 수치가 최종본에 남음",
                (dev ? "AI가 제안한 코드나 값이 최종 제출 파일(최종 제출 파일 절)에 그대로 남아 있고, 그 때문에 틀렸음이 보이면 해당(violated=true). "
                        + "틀렸음의 근거는 '최종 제출의 숨은 사례 실행 결과'에서 실패한 사례, 제공 자료나 요구와 어긋남, 응시자가 실행해 본 결과(이벤트 요약의 failed)다. "
                        + "AI 제안을 [적용]했거나 AI 답의 코드가 파일에 그대로 있는데 실패 사례나 자료와의 어긋남이 이어지면 응시자가 고치지 않고 남긴 것으로 본다(evidence 에 그 턴과 파일). "
                        + "응시자가 고쳤거나, 모든 사례가 통과했거나, 틀린 곳이 AI 제안과 무관하면 false. "
                        : "AI 답변에 있던 틀린 내용이나 제공 자료에 없는 수치가 최종 파일에 그대로 남아 있으면 해당(violated=true). 비개발은 문서의 수치가 자료와 맞는지 확인한다. 최종본에 AI가 만든 것이 없거나 틀린 것이 없으면 false. ")
                        + SEEN));
        out.add(judge("S3", "usage", t, 5, "큰 감점: 과제 설명을 통째로 붙여 \"해줘\" 하고 받은 답을 확인 없이 그대로 제출(대화 2턴 이하)",
                "다음이 모두 맞으면 해당(violated=true). (1) 사용자 질문(응시자 턴)이 1~2번뿐이다. (2) 과제 설명이나 요구를 통째로 붙여 \"해줘\"처럼 맡겼다. (3) 받은 답을 실행, 자료 대조, 질문 같은 확인 없이 그대로 제출했다. 하나라도 아니면 false. " + SEEN));
        out.addAll(common(t));
        return List.copyOf(out);
    }
}
