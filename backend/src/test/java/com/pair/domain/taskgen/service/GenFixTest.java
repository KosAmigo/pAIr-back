package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pair.domain.taskgen.dto.AltSolutionDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenFixOutcomeDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixRunDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 마지막 실패 직전 마무리 수정(GenFixService, 생성기 끝 부분)을 AI 없이 확인한다 */
class GenFixTest {

    private static final GenCheckResultDto SHAPE = new GenCheckResultDto(BizCheckService.SHAPE_LAYOUT, false, "문단이 너무 김");
    private static final GenCheckResultDto SHAPE_FILLER = new GenCheckResultDto(BizCheckService.SHAPE_LAYOUT + BizPipelineService.FILLER_SUFFIX, false, "문단이 너무 김");
    private static final GenCheckResultDto DUP = new GenCheckResultDto(TaskPipelineService.DUPLICATE_CHECK, false, "같은 문장");
    private static final GenCheckResultDto LEAK = new GenCheckResultDto(TaskPipelineService.LEAK_A_GATE, false, "답 노출");
    private static final GenCheckResultDto SOLVE = new GenCheckResultDto(BizCheckService.SOLVE, false, "풀이 실패");
    private static final GenCheckResultDto COST_CAP = new GenCheckResultDto(TaskGeneratorService.COST_CAP_CHECK, false, "비용 상한");

    private static GenFixService service(TaskFixAgentService agent, String mode, String checks) {
        return new GenFixService(agent, mode, checks);
    }

    private static TaskFixTaskDto task(String... pages) {
        return GenFixService.toTask("t", List.of("설명 3개월"), List.of("1. 요구"), List.of(new BizDraftDto.DocDraft("자료/보고서.pdf", List.of(pages))));
    }

    private static TaskFixResultDto result(String verdict, double cost) {
        return new TaskFixResultDto(verdict, List.of("사유"), List.of(), List.of(), List.of(), List.of(), 0, cost, false);
    }

    @Test
    @DisplayName("스위치는 기본 off, on 이면 켜진다")
    void switchDefaultsOff() {
        assertThat(service(null, "off", "").finalFixOn()).isFalse();
        assertThat(service(null, "", "").finalFixOn()).isFalse();
        assertThat(service(null, "on", "").finalFixOn()).isTrue();
    }

    @Test
    @DisplayName("남은 fail 이 모두 목록 안일 때만 대상이다: 관련 적은 문서 꼬리표는 같은 검사, 답 노출 게이트, 풀이, 비용 상한이 섞이면 아니다")
    void eligibleOnlyListedChecks() {
        var svc = service(null, "on", "");
        assertThat(svc.eligible(List.of(SHAPE, DUP))).isTrue();
        assertThat(svc.eligible(List.of(SHAPE_FILLER))).isTrue();
        assertThat(svc.eligible(List.of(SHAPE, LEAK))).isFalse();
        assertThat(svc.eligible(List.of(SHAPE, SOLVE))).isFalse();
        assertThat(svc.eligible(List.of(SHAPE, COST_CAP))).isFalse();
        assertThat(svc.eligible(List.of())).isFalse();
    }

    @Test
    @DisplayName("목록은 설정으로 바꾼다(세미콜론 구분): 바꾸면 기본 목록은 쓰지 않는다")
    void listFromSettings() {
        var svc = service(null, "on", " " + TaskPipelineService.DUPLICATE_CHECK + " ; ");
        assertThat(svc.eligible(List.of(DUP))).isTrue();
        assertThat(svc.eligible(List.of(SHAPE))).isFalse();
    }

    @Test
    @DisplayName("사실 훼손: 숫자, 날짜, 직함 붙은 이름, 소제목이 바뀌면 잡고, 말만 바뀌면 훼손 없음")
    void damageDetection() {
        var before = task("## 1. 개요\n김민수 과장이 2026-10-05에 3200원을 승인했다.");
        assertThat(GenFixService.damage(before, task("## 1. 개요\n김민수 과장이 2026-10-05에 3200원 승인을 마쳤다."))).isEmpty();
        assertThat(GenFixService.damage(before, task("## 1. 개요\n김민수 과장이 2026-10-05에 3400원을 승인했다."))).contains("숫자가 바뀜");
        assertThat(GenFixService.damage(before, task("## 1. 개요\n김민수 과장이 2026-10-12에 3200원을 승인했다."))).contains("날짜가 바뀜");
        assertThat(GenFixService.damage(before, task("## 1. 개요\n박지훈 과장이 2026-10-05에 3200원을 승인했다."))).contains("이름이 바뀜");
        assertThat(GenFixService.damage(before, task("## 2. 정리\n김민수 과장이 2026-10-05에 3200원을 승인했다."))).contains("소제목이 바뀜");
    }

    @Test
    @DisplayName("되돌려 쓰기: 필요한 문서는 글 단계로, 관련 적은 문서는 머리 정보를 뗀 글로, 바뀌지 않은 파일은 그대로")
    void applyBack() {
        var w = new BizWritingDto(List.of("설명"), List.of("1. 요구"), List.of(new BizDraftDto.DocDraft("자료/보고서.pdf", List.of("원문"))), "후속");
        var f = new FillerDto(List.of(new DevDraftDto.FileDraft("자료/관련.pdf", "원문 필러"), new DevDraftDto.FileDraft("자료/표.csv", "a,b")));
        List<TaskFixDocDto> docs = new ArrayList<>();
        docs.add(new TaskFixDocDto("description", "", null, List.of("설명")));
        docs.add(new TaskFixDocDto("자료/보고서.pdf", "", null, List.of("고친 글")));
        docs.add(new TaskFixDocDto("자료/관련.pdf", "", null, List.of("고친 필러")));
        var fixed = new TaskFixTaskDto("t", "BIZ", docs, Map.of(), List.of(), List.of());

        var nw = GenFixService.applyWriting(w, fixed);
        assertThat(nw.documents().getFirst().pages()).containsExactly("고친 글");
        assertThat(nw.requirements()).isEqualTo(w.requirements());
        assertThat(nw.taskFollowUp()).isEqualTo("후속");
        var nf = GenFixService.applyFiller(f, fixed);
        assertThat(nf.files().get(0).content()).isEqualTo("고친 필러");
        assertThat(nf.files().get(1)).isEqualTo(f.files().get(1));
    }

    @Test
    @DisplayName("에이전트 결과: 공개 후보면 고친 사본, 공개 안 함이나 예외면 고친 글 없이 쓴 비용만")
    void attemptOutcomes() {
        var agent = mock(TaskFixAgentService.class);
        var t = task("원문");
        var svc = service(agent, "on", "");

        when(agent.runWithCopy(any(), any(), any())).thenReturn(new TaskFixRunDto(result(TaskFixResultDto.PUBLISH, 0.12), t));
        var fixed = svc.attempt(t, List.of(SHAPE));
        assertThat(fixed.fixed()).isSameAs(t);
        assertThat(fixed.costUsd()).isEqualTo(0.12);

        when(agent.runWithCopy(any(), any(), any())).thenReturn(new TaskFixRunDto(result(TaskFixResultDto.HIDE, 0.2), t));
        var hidden = svc.attempt(t, List.of(SHAPE));
        assertThat(hidden.fixed()).isNull();
        assertThat(hidden.costUsd()).isEqualTo(0.2);

        when(agent.runWithCopy(any(), any(), any())).thenThrow(new IllegalStateException("모델 오류"));
        var failed = svc.attempt(t, List.of(SHAPE));
        assertThat(failed.fixed()).isNull();
        assertThat(failed.costUsd()).isZero();
    }

    // ---- 생성기 끝 부분 ----

    /** 마무리 수정 결과를 정해 둘 수 있는 가짜 실행. 처음 글은 계속 실패한다 */
    static class FixRun extends TaskReviewLoopTest.FakeRun {
        final GenFixOutcomeDto<DevDraftDto> outcome;
        int finalFixCalls;

        FixRun(List<DevDraftDto> drafts, GenFixOutcomeDto<DevDraftDto> outcome) {
            super(drafts);
            this.outcome = outcome;
        }

        @Override
        public GenFixOutcomeDto<DevDraftDto> finalFix(DevDraftDto draft, List<GenCheckResultDto> failed, GenFixService fixer) {
            finalFixCalls++;
            return outcome;
        }
    }

    /** 비개발 생성기처럼 보이게 한 시험 도구(마무리 수정은 비개발만 한다) */
    static class BizLikeHarness extends TaskReviewLoopTest.Harness {
        BizLikeHarness(FixRun run, boolean on, boolean eligible) {
            super(new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, new ReviewResultDto(List.of())).add(AltSolutionDto.class, new AltSolutionDto(List.of())), run, "EXEC");
            var fixer = mock(GenFixService.class);
            when(fixer.finalFixOn()).thenReturn(on);
            when(fixer.eligible(any())).thenReturn(eligible);
            setGenFix(fixer);
        }

        @Override
        protected boolean devTrack() {
            return false;
        }
    }

    private static DevDraftDto draft(String line) {
        return TaskGenFixtures.edit(TaskGenFixtures.good(), b -> b.description(List.of("쿠폰 두 장을 쓰면 결제 금액이 이상합니다.", line)));
    }

    private static List<DevDraftDto> failing() {
        return List.of(draft("EXEC"), draft("EXEC"), draft("EXEC"), draft("EXEC"), draft("EXEC"), draft("EXEC"), draft("EXEC"));
    }

    @Test
    @DisplayName("고친 글이 코드 검사를 모두 통과하면 고친 본을 검사 통과로 저장하고, 비용을 report 에 남기고, AI 검사를 안 돌렸다는 경고를 붙인다")
    void fixedDraftIsSaved() {
        var fixed = new GenFixOutcomeDto<>(draft("확인하세요."), 0.1, Map.of("outcome", "fixed", "costUsd", 0.1));
        var run = new FixRun(failing(), fixed);
        var h = new BizLikeHarness(run, true, true);

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(run.finalFixCalls).isEqualTo(1);
        assertThat(o.passed()).isTrue();
        assertThat(h.saved.description()).contains("확인하세요.");
        assertThat(h.report.details().get("finalFix")).asList().hasSize(1);
        assertThat(h.report.checks()).anyMatch(c -> c.name().equals(TaskGeneratorService.FINAL_FIX_UNVERIFIED) && !c.ok());
    }

    @Test
    @DisplayName("고친 글에서 답 노출 재검사가 걸리면 고친 본을 쓰지 않고 원래 실패본을 저장한다")
    void leakAfterFixKeepsOriginal() {
        var fixed = new GenFixOutcomeDto<>(draft("확인하세요."), 0.1, Map.of("outcome", "fixed"));
        var run = new FixRun(failing(), fixed);
        var ai = new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class,
                new ReviewResultDto(List.of(new ReviewResultDto.Violation("M5", "확인하세요.", "description", "정답을 드러내지 않게 고친다"))));
        var h = new TaskReviewLoopTest.Harness(ai, run, "EXEC") {
            {
                var fixer = mock(GenFixService.class);
                when(fixer.finalFixOn()).thenReturn(true);
                when(fixer.eligible(any())).thenReturn(true);
                setGenFix(fixer);
            }

            @Override
            protected boolean devTrack() {
                return false;
            }
        };

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(run.finalFixCalls).isEqualTo(1);
        assertThat(o.passed()).isFalse();
        assertThat(h.saved.description()).contains("EXEC").doesNotContain("확인하세요.");
        assertThat(h.report.details().get("finalFix").toString()).contains("leakRecheck");
        assertThat(h.report.checks()).noneMatch(c -> c.name().equals(TaskGeneratorService.FINAL_FIX_UNVERIFIED));
    }

    @Test
    @DisplayName("답 노출 재검사 호출이 실패해도 확인 못 한 고친 본은 쓰지 않는다")
    void leakRecheckOutageKeepsOriginal() {
        var fixed = new GenFixOutcomeDto<>(draft("확인하세요."), 0.1, Map.of("outcome", "fixed"));
        var run = new FixRun(failing(), fixed);
        var ai = new TaskPipelineServiceTest.StageAi() {
            @Override
            public <T> Output<T> generate(String model, String system, String user, Class<T> type, int maxTokens, String effort) {
                if (type == ReviewResultDto.class) throw new IllegalStateException("호출 실패");
                return super.generate(model, system, user, type, maxTokens, effort);
            }
        };
        var h = new TaskReviewLoopTest.Harness(ai, run, "EXEC") {
            {
                var fixer = mock(GenFixService.class);
                when(fixer.finalFixOn()).thenReturn(true);
                when(fixer.eligible(any())).thenReturn(true);
                setGenFix(fixer);
            }

            @Override
            protected boolean devTrack() {
                return false;
            }
        };

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(o.passed()).isFalse();
        assertThat(h.saved.description()).doesNotContain("확인하세요.");
    }

    @Test
    @DisplayName("고친 글이 코드 검사를 아직 통과하지 못하면 원래 실패본을 그대로 저장한다(기존보다 나빠지지 않는다)")
    void stillFailingKeepsOriginal() {
        var bad = new GenFixOutcomeDto<>(draft("EXEC 고침"), 0.1, Map.of("outcome", "fixed"));
        var run = new FixRun(failing(), bad);
        var h = new BizLikeHarness(run, true, true);

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(o.passed()).isFalse();
        assertThat(h.saved.description()).contains("EXEC").doesNotContain("EXEC 고침");
        assertThat(h.report.checks()).noneMatch(c -> c.name().equals(TaskGeneratorService.FINAL_FIX_UNVERIFIED));
        assertThat(h.report.details().get("finalFix")).asList().hasSize(1);
    }

    @Test
    @DisplayName("에이전트가 못 고쳤으면(고친 글 없음) 원래 실패본을 저장하고 쓴 비용만 기록한다")
    void handedOverKeepsOriginal() {
        var run = new FixRun(failing(), new GenFixOutcomeDto<>(null, 0.2, Map.of("outcome", "handedOver")));
        var h = new BizLikeHarness(run, true, true);

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(o.passed()).isFalse();
        assertThat(h.saved.description()).contains("EXEC");
        assertThat(h.report.details().get("finalFix")).asList().hasSize(1);
    }

    @Test
    @DisplayName("에이전트 도구는 허용 목록 검사만 막는 실패로 보고 나머지는 경고로 낮춘다(저장 직전 코드 재검사는 따로 모든 fail 을 본다)")
    void agentSeesOnlyAllowListAsBlocking() {
        var date = new GenCheckResultDto("날짜", false, "d");
        var shape = new GenCheckResultDto(TaskFixCheckService.SHAPE_LAYOUT, false, "s");

        var scoped = TaskFixToolService.scoped(java.util.Set.of(TaskFixCheckService.SHAPE_LAYOUT), List.of(date, shape));

        assertThat(scoped).extracting(GenCheckResultDto::needsRegeneration).containsExactly(false, true);
        assertThat(TaskFixToolService.scoped(java.util.Set.of(), List.of(date, shape))).extracting(GenCheckResultDto::needsRegeneration).containsExactly(true, true);
        assertThat(GenFixService.agentNames(java.util.Set.of(BizCheckService.SHAPE_LAYOUT, BizCheckService.SHAPE_STYLE)))
                .containsExactlyInAnyOrder(TaskFixCheckService.SHAPE_LAYOUT, TaskFixCheckService.SHAPE_STYLE);
    }

    @Test
    @DisplayName("꺼져 있거나 남은 fail 이 목록 밖이면 에이전트를 부르지 않고 지금과 똑같이 저장한다")
    void notCalledWhenOffOrIneligible() {
        var fixed = new GenFixOutcomeDto<>(draft("확인하세요."), 0.1, Map.of("outcome", "fixed"));
        var off = new FixRun(failing(), fixed);
        var offOutcome = new BizLikeHarness(off, false, true).generate(TaskGenFixtures.form(), 1, s -> {});
        assertThat(off.finalFixCalls).isZero();
        assertThat(offOutcome.passed()).isFalse();

        var other = new FixRun(failing(), fixed);
        var otherOutcome = new BizLikeHarness(other, true, false).generate(TaskGenFixtures.form(), 1, s -> {});
        assertThat(other.finalFixCalls).isZero();
        assertThat(otherOutcome.passed()).isFalse();
    }

    @Test
    @DisplayName("개발 과제는 켜져 있어도 손대지 않는다")
    void devUntouched() {
        var run = new FixRun(failing(), new GenFixOutcomeDto<>(draft("확인하세요."), 0.1, Map.of("outcome", "fixed")));
        var h = new TaskReviewLoopTest.Harness(new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, new ReviewResultDto(List.of())).add(AltSolutionDto.class, new AltSolutionDto(List.of())), run, "EXEC");
        var fixer = mock(GenFixService.class);
        when(fixer.finalFixOn()).thenReturn(true);
        when(fixer.eligible(any())).thenReturn(true);
        h.setGenFix(fixer);

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(run.finalFixCalls).isZero();
        assertThat(o.passed()).isFalse();
    }
}
