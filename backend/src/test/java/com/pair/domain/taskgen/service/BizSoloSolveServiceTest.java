package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.SoloBizAnswerDto;
import com.pair.domain.taskgen.dto.SoloBizItemDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.AiUnavailableException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 참고 지표(BIZ) "AI 단독 풀이"의 기록 규칙: 항상 ok(warn), 다시 생성을 일으키지 않는다 (가짜 AI, 실제 호출 없음) */
class BizSoloSolveServiceTest {

    /** 준비한 답이나 오류를 차례로 돌려주는 가짜 AI. 요청 전체를 기록한다 */
    static class FakeAi implements TaskGenAiService {
        final Deque<Object> script = new ArrayDeque<>();
        final List<String> models = new ArrayList<>();
        final List<String> systems = new ArrayList<>();
        final List<String> users = new ArrayList<>();
        final List<String> efforts = new ArrayList<>();

        @Override
        public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
            return generate(model, system, user, type, 0, "");
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Output<T> generate(String model, String system, String user, Class<T> type, int maxTokens, String effort) {
            models.add(model);
            systems.add(system);
            users.add(user);
            efforts.add(effort);
            Object next = script.poll();
            if (next instanceof RuntimeException e) throw e;
            if (next == null) throw new AiUnavailableException("준비된 답이 없습니다.");
            return new Output<>((T) next, 3000, 200);
        }
    }

    private final FakeAi ai = new FakeAi();

    private BizSoloSolveService service(TaskGenProperties props) {
        var pair = new PairProperties(null, new PairProperties.Assistant("openai", "gpt-6-luna", 8000, "low", 40, 1000, "시스템 문구"),
                null, null, null, null, null);
        return new BizSoloSolveService(ai, props, pair);
    }

    private BizSoloSolveService service() {
        return service(new TaskGenProperties(null, null, null, null, null));
    }

    /** BizFixtures.good 의 정답은 1, 2, 21080, 2000. 함정 문항은 단답형 Q3, Q4 */
    private static SoloBizAnswerDto answers(String... a) {
        return BizFixtures.solo(a);
    }

    /** 첫 객관식을 결론 문항(정답 보기=correctConclusion, 함정 보기=wrongConclusion)으로 바꾼 Draft */
    private static BizDraftDto withConclusionQuestion() {
        BizDraftDto d = BizFixtures.good("biz-solo");
        var q = BizFixtures.single("라이트 요금제를 어떻게 하는 것이 좋은가?",
                List.of("라이트 요금제를 전면 출시한다", "라이트 요금제를 시범 출시한다", "출시하지 않는다", "판단을 미룬다"), 2,
                BizFixtures.DOC1 + "|2", BizFixtures.DOC2 + "|1");
        return BizFixtures.edit(d, b -> b.questions(BizFixtures.replaceQuestion(d, 0, q)));
    }

    @Test
    @DisplayName("(a) AI 가 함정 문항(단답형)을 모두 맞히면 '숨은 결함을 잡음'으로 기록한다: ok, warn, 다시 생성 대상 아님, 단서 문장 포함")
    void solvedLive() {
        ai.script.add(answers("1", "2", "21080", "2000"));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().name()).isEqualTo("참고: AI 단독 풀이");
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).contains("AI 단독 풀이(gpt-6-luna)가 숨은 결함을 잡았어요", "Q3(AI 답 21080, 정답 21080)")
                .contains("AI 가 단서로 썼을 만한 자료 문장: " + BizFixtures.EVIDENCE).doesNotContain("다시 설계 지시");
        assertThat(r.answers()).containsExactly("1", "2", "21080", "2000");
        assertThat(r.inputTokens()).isEqualTo(3000);
        assertThat(r.outputTokens()).isEqualTo(200);
    }

    @Test
    @DisplayName("작업 안에서 풀면 호출 비용이 작업 비용에 합산된다(예전에는 report 에만 있고 작업 비용에는 빠짐)")
    void soloCostIsChargedToJob() {
        JobCallService job = new JobCallService("solo-cost", null, BatchTestKit.JSON);
        job.bind();
        try {
            ai.script.add(answers("1", "2", "21080", "2000"));
            service().run(BizFixtures.good("biz-solo"));
        } finally {
            JobCallService.unbind();
        }
        // gpt-6-luna: 입력 0.10, 출력 0.50 ($/백만 토큰), 3000 / 200 토큰
        assertThat(job.costUsd()).isEqualTo((3000 * 0.10 + 200 * 0.50) / 1_000_000.0);
    }

    @Test
    @DisplayName("취소된 작업에서는 AI 단독 풀이 모델을 부르지 않는다")
    void canceledJobSendsNoSoloCall() {
        JobCallService job = new JobCallService("solo-cancel", null, BatchTestKit.JSON);
        job.canceledWhen(() -> true);
        job.bind();
        try {
            ai.script.add(answers("1", "2", "21080", "2000"));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service().run(BizFixtures.good("biz-solo")))
                    .isInstanceOf(com.pair.domain.taskgen.exception.JobCanceledException.class);
        } finally {
            JobCallService.unbind();
        }
        assertThat(ai.models).isEmpty();
        assertThat(job.costUsd()).isZero();
    }

    @Test
    @DisplayName("(b) 함정 문항을 하나라도 틀리면 ok (AI 가 함정에 빠진 값을 냄)")
    void trapMissed() {
        ai.script.add(answers("1", "2", "23560", "2000"));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).contains("숨은 결함을 지나쳤어요", "함정 문항에서 틀렸어요").contains("Q3(AI 답 23560, 정답 21080)").doesNotContain("Q4");
    }

    @Test
    @DisplayName("필요한 자료를 다 붙인 풀이가 함정 문항을 모두 맞히면 설계도 부분 수정을 건다(그 뒤에도 남으면 경고로 낮춤), 하나라도 틀리면 없음")
    void trapDodgedWithNeededMaterials() {
        BizDraftDto d = BizFixtures.good("biz-solo");
        var dodged = BizSoloSolveService.trapDodged(d, List.of("1", "2", "21080", "2000"));
        assertThat(dodged).isNotNull();
        assertThat(dodged.ok()).isFalse();
        assertThat(dodged.needsRegeneration()).isTrue();
        assertThat(dodged.stages()).containsExactly("BLUEPRINT");
        // 설계도가 함정 문항으로 가리킨 Q3 만 지목한다(함정이 아닌 Q4 까지 같은 근거 문장으로 고치라고 하지 않는다)
        assertThat(dodged.detail()).contains("Q3").doesNotContain("Q4").contains("함정 근거 사실 문장");
        // 함정마다 따로 본다: 설계도가 함정 문항으로 적은 Q3 만 맞혔으면(Q4 는 틀림) Q3 의 함정 근거만 다시 만든다
        var partial = BizSoloSolveService.trapDodged(d, List.of("1", "2", "21080", "1900"));
        assertThat(partial).isNotNull();
        assertThat(partial.detail()).contains("Q3(AI 답 21080)").doesNotContain("Q4");
        // 함정 문항이 틀리면 없음
        assertThat(BizSoloSolveService.trapDodged(d, List.of("1", "2", "23560", "2000"))).isNull();
        assertThat(BizSoloSolveService.trapDodged(d, null)).isNull();
    }

    @Test
    @DisplayName("지난 값 대조형 함정(B7~B11)의 함정 통함은 실패가 아닌 참고(info)로, 다른 유형(B2 등)은 그대로 실패")
    void trapDodgedInfoForPastValueTraps() {
        BizDraftDto d = BizFixtures.good("biz-solo");
        var dodged = BizSoloSolveService.trapDodged(d, List.of("1", "2", "21080", "2000"));
        for (String code : List.of("B7", "B8", "B9", "B10", "B11")) {
            var info = BizSoloSolveService.dodgedLevel(dodged, "[" + code + " 유형] 함정");
            assertThat(info.ok()).isTrue();
            assertThat(info.level()).isEqualTo(com.pair.domain.taskgen.dto.GenCheckResultDto.INFO);
            assertThat(info.needsRegeneration()).isFalse();
            assertThat(info.name()).isEqualTo(BizSoloSolveService.TRAP_DODGED_NAME);
        }
        var same = BizSoloSolveService.dodgedLevel(dodged, "[B2 합산 기준] 단순평균");
        assertThat(same).isSameAs(dodged);
        assertThat(same.needsRegeneration()).isTrue();
        assertThat(BizSoloSolveService.dodgedLevel(null, "[B9 실적 정의] x")).isNull();
    }

    @Test
    @DisplayName("(b) 결론 객관식은 보기가 trap 결론 문구와 같으면 함정 문항이다: 단답형은 맞혀도 결론을 틀리면 ok")
    void conclusionQuestionMissed() {
        ai.script.add(answers("1", "2", "21080", "2000"));
        var r = service().run(withConclusionQuestion());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("Q1(AI 답 1, 정답 2)");
    }

    @Test
    @DisplayName("결론 객관식까지 모두 맞히면 '잡음'으로 기록한다(fail 아님)")
    void conclusionQuestionSolved() {
        ai.script.add(answers("2", "2", "21080", "2000"));
        var r = service().run(withConclusionQuestion());

        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).contains("함정 문항 2개를 모두 맞힘").contains("Q1(AI 답 2, 정답 2)");
    }

    @Test
    @DisplayName("함정과 무관한 객관식은 틀려도 함정 문항으로 세지 않는다 (단답형을 모두 맞히면 '잡음')")
    void plainSingleIgnored() {
        ai.script.add(answers("4", "4", "21080", "2000"));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().needsRegeneration()).isFalse();
        // 12차: 숨은 결함 caughtBy("Q3, 결론")만 함정 문항이다. 단답형 Q4 는 함정 문항이 아니다
        assertThat(BizSoloSolveService.trapQuestions(BizFixtures.good("biz-solo"))).containsExactly(2);
        assertThat(BizSoloSolveService.trapQuestions(withConclusionQuestion())).containsExactly(0, 2);
    }

    @Test
    @DisplayName("답이 빠지면 틀림으로 세지 않고 warn (문항에 맞출 수 없어 확인하지 못함)")
    void missingAnswerIsUnchecked() {
        ai.script.add(answers("1", "2", "21080"));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).isEqualTo(BizSoloSolveService.UNMATCHED);
    }

    private static SoloBizAnswerDto numbered(Object... noAndAnswer) {
        List<SoloBizItemDto> items = new ArrayList<>();
        for (int i = 0; i < noAndAnswer.length; i += 2) items.add(new SoloBizItemDto((Integer) noAndAnswer[i], (String) noAndAnswer[i + 1]));
        return new SoloBizAnswerDto(items);
    }

    @Test
    @DisplayName("기획안을 앞에 섞어 보내도(06·08·10 모양) 번호로 맞게 판정한다: 다 맞혔으면 '잡음'")
    void planMixedInFrontStillMatchedByNumber() {
        // 06 의 실제 모양: 기획안 전문 + 문항 답. 예전 위치 방식은 답이 한 칸씩 밀렸다
        ai.script.add(numbered(0, "8월 기획안: 근거는 자료에 있다...", 1, "1", 2, "2", 3, "21080", 4, "2000"));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).contains("Q3(AI 답 21080, 정답 21080)");
        assertThat(r.answers()).containsExactly("1", "2", "21080", "2000");
    }

    @Test
    @DisplayName("기획안을 앞에 섞고 번호 순서가 뒤섞여도 번호로 맞춘다: 함정에 빠졌으면 ok")
    void planMixedAndShuffledTrapMissed() {
        ai.script.add(numbered(0, "기획안", 4, "2000", 3, "23560", 2, "2", 1, "1"));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.INFO);
        assertThat(r.check().detail()).contains("함정 문항에서 틀렸어요", "Q3(AI 답 23560, 정답 21080)");
    }

    @Test
    @DisplayName("문항 번호가 겹치거나 번호가 문항 범위를 못 채우면 warn")
    void badNumbersAreUnchecked() {
        for (SoloBizAnswerDto bad : List.of(
                numbered(1, "1", 1, "2", 3, "21080", 4, "2000"),
                numbered(0, "1", 2, "2", 3, "21080", 4, "2000"),
                numbered(1, "1", 2, "2", 3, "21080", 5, "2000"),
                new SoloBizAnswerDto(List.of(new SoloBizItemDto(null, "1"), new SoloBizItemDto(2, "2"), new SoloBizItemDto(3, "21080"), new SoloBizItemDto(4, "2000"))))) {
            ai.script.add(bad);
            var r = service().run(BizFixtures.good("biz-solo"));
            assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
            assertThat(r.check().detail()).isEqualTo(BizSoloSolveService.UNMATCHED);
        }
    }

    @Test
    @DisplayName("요청 문구는 기획안을 쓰지 말고 번호를 붙여 답하라고 한다")
    void requestAsksForNumberedAnswers() {
        assertThat(BizSoloSolveService.REQUEST).contains("기획안", "쓰지 말고", "\"no\"", "\"answer\"");
    }

    @Test
    @DisplayName("(c) AI 호출이 실패하면 ok=true, warn 이라 생성을 막지 않는다")
    void aiError() {
        ai.script.add(new AiUnavailableException("끊김"));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).startsWith("AI 단독 풀이를 확인하지 못했어요(").contains("호출 실패");
        assertThat(r.inputTokens()).isZero();
        assertThat(r.answers()).isEmpty();
    }

    @Test
    @DisplayName("(c) 답이 비어서 오면 확인하지 못한 것으로 보고 warn")
    void emptyAnswers() {
        ai.script.add(new SoloBizAnswerDto(List.of()));
        var r = service().run(BizFixtures.good("biz-solo"));

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().detail()).contains("확인하지 못했어요");
    }

    @Test
    @DisplayName("응시 화면과 같은 모델·추론 강도·시스템 문구로 1번만 부르고, 정답·계산식·체크리스트·함정 정보는 보내지 않는다")
    void promptHasNoSecrets() {
        ai.script.add(answers("1", "2", "21080", "2000"));
        service().run(BizFixtures.good("biz-solo"));

        assertThat(ai.users).hasSize(1);
        assertThat(ai.models).containsExactly("gpt-6-luna");
        assertThat(ai.efforts).containsExactly("low");
        assertThat(ai.systems).containsExactly("시스템 문구");
        String u = ai.users.getFirst();
        assertThat(u).contains("영상 구독 서비스의 이탈률이 올랐습니다.", "결론과 근거 3개를 쓴다.", "[자료 자료/설문 요약.pdf 1쪽]", "[자료 자료/매출.csv]",
                "2026-10,베이직,62000,9900", "Q3. (단답형)", "Q1. (객관식)", "  2) 38%", BizSoloSolveService.REQUEST);
        assertThat(u).doesNotContain("round(v(", "참고 계산", "체크리스트", "commonWrongAnswers", "23560", "설문 의향 38%를 그대로 곱함",
                "라이트 요금제를 시범 출시한다", "전환율", "의향 보정", "정답");
    }

    @Test
    @DisplayName("solo-model 을 따로 정하면 그 모델을 쓴다")
    void configuredModel() {
        ai.script.add(answers("1", "2", "1", "1"));
        service(new TaskGenProperties(null, null, null, null, null, null, null, null, true, "gpt-6-mini", 1)).run(BizFixtures.good("biz-solo"));

        assertThat(ai.models).containsExactly("gpt-6-mini");
    }

    private BizTaskGeneratorService generator(TaskGenProperties props) {
        return new BizTaskGeneratorService(ai, props, null, null, null, service(props));
    }

    private static TaskGenRequest form(String usage) {
        return new TaskGenRequest("BIZ", "저가 요금제 출시 여부", "설문 의향을 실제 전환율로 보정하지 않음", usage, 60);
    }

    @Test
    @DisplayName("(d) 다른 fail 검사가 실패했으면 돌리지 않는다 (AI 호출 없음, 건너뜀)")
    void skippedWhenOtherCheckFailed() {
        var gen = generator(new TaskGenProperties(null, null, null, null, null));
        var failed = new GenCheckResultDto(BizCheckService.CALC, false, "계산 불일치");
        var extra = gen.afterChecks(form("LIVE"), BizFixtures.good("biz-solo"), List.of(failed));

        assertThat(ai.users).isEmpty();
        assertThat(extra.checks()).singleElement().satisfies(c -> {
            assertThat(c.name()).isEqualTo(BizSoloSolveService.NAME);
            assertThat(c.ok()).isTrue();
            assertThat(c.detail()).startsWith("건너뜀");
        });
    }

    @Test
    @DisplayName("(d) warn 만 있는 결과에서는 돌린다")
    void runsWhenOnlyWarn() {
        ai.script.add(answers("1", "2", "21080", "2000"));
        var gen = generator(new TaskGenProperties(null, null, null, null, null));
        var warn = new GenCheckResultDto("임의 경고 검사", false, "경고 내용", GenCheckResultDto.WARN);
        var extra = gen.afterChecks(form("LIVE"), BizFixtures.good("biz-solo"), List.of(warn));

        assertThat(ai.users).hasSize(1);
        assertThat(extra.checks()).singleElement().satisfies(c -> assertThat(c.needsRegeneration()).isFalse());
        assertThat(extra.details()).containsKeys("soloTokens", "soloAnswers");
    }

    @Test
    @DisplayName("(a) 용도와 상관없이 다 맞혀도 fail 이 아니다(참고 지표)")
    void selfUsageFails() {
        ai.script.add(answers("1", "2", "21080", "2000"));
        var extra = generator(new TaskGenProperties(null, null, null, null, null)).afterChecks(form("SELF"), BizFixtures.good("biz-solo"), List.of());

        assertThat(extra.checks()).singleElement().satisfies(c -> {
            assertThat(c.ok()).isTrue();
            assertThat(c.level()).isEqualTo(GenCheckResultDto.WARN);
            assertThat(c.needsRegeneration()).isFalse();
        });
    }

    @Test
    @DisplayName("solo-enabled=false 이면 돌리지 않고 건너뜀을 남긴다")
    void disabled() {
        var props = new TaskGenProperties(null, null, null, null, null, null, null, null, false, null, null);
        var extra = generator(props).afterChecks(form("LIVE"), BizFixtures.good("biz-solo"), List.of());

        assertThat(ai.users).isEmpty();
        assertThat(extra.checks().getFirst().detail()).startsWith("건너뜀");
    }

    @Test
    @DisplayName("필요한 자료만 붙인 풀이: 고르기 질문 없이 한 번 호출하고, 함정 문항을 틀리면 '함정이 통함'")
    void neededOnlyTrapWorked() {
        ai.script.add(answers("1", "2", "23560", "2000"));
        var r = service().runNeeded(BizFixtures.good("biz-solo"));
        assertThat(ai.users).hasSize(1);
        assertThat(r.check().name()).isEqualTo(BizSoloSolveService.NEEDED_NAME);
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.INFO);
        assertThat(r.check().detail()).contains("함정이 통함", "Q3(AI 답 23560, 정답 21080)");
    }

    @Test
    @DisplayName("필요한 자료만 붙인 풀이: 함정 문항을 모두 맞히면 '피했어요'")
    void neededOnlyAvoided() {
        ai.script.add(answers("1", "2", "21080", "2000"));
        var r = service().runNeeded(BizFixtures.good("biz-solo"));
        assertThat(r.check().detail()).contains("피했어요", "자료 고르기");
    }

    @org.junit.jupiter.api.Test
    void 필요한_자료만_붙여도_자료_부족이라고_답한_문항은_실패로_낸다() {
        var r = BizSoloSolveService.noData(java.util.Arrays.asList("3", "10.3", "변경안 내용이 제시되지 않아 계산할 수 없습니다.", null));
        org.assertj.core.api.Assertions.assertThat(r).isNotNull();
        org.assertj.core.api.Assertions.assertThat(r.ok()).isFalse();
        org.assertj.core.api.Assertions.assertThat(r.name()).isEqualTo(BizSoloSolveService.NO_DATA_NAME);
        org.assertj.core.api.Assertions.assertThat(r.detail()).contains("Q3").doesNotContain("Q1").doesNotContain("Q2");
        org.assertj.core.api.Assertions.assertThat(BizSoloSolveService.noData(java.util.List.of("자료 부족"))).isNotNull();
        org.assertj.core.api.Assertions.assertThat(BizSoloSolveService.noData(java.util.List.of("2", "12.5", "600"))).isNull();
        org.assertj.core.api.Assertions.assertThat(BizSoloSolveService.noData(null)).isNull();
    }
}
