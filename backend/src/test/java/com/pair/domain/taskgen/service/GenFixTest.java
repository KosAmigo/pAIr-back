package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenFixOutcomeDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixRunDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 생성 중 품질 게이트 실패를 과제 수정 에이전트가 고치는 자리(GenFixService, 생성기 루프)를 AI 없이 확인한다 */
class GenFixTest {

    private static final GenCheckResultDto TEXT_FAIL = new GenCheckResultDto(TaskPipelineService.DUPLICATE_CHECK, false, "같은 문장이 두 번 나옴");
    private static final GenCheckResultDto DATE_FAIL = new GenCheckResultDto(BizDocDateGuardService.CHECK, false, "작성일이 맞지 않음");
    private static final GenCheckResultDto TRAP_FAIL = new GenCheckResultDto(BizCheckService.TRAP, false, "함정 근거가 없음");
    private static final GenCheckResultDto KEY_FAIL = new GenCheckResultDto(TaskPipelineService.KEY_GATE, false, "정답 키가 틀림");
    private static final GenCheckResultDto BLUEPRINT_FAIL = new GenCheckResultDto(TaskPipelineService.CHOICE_CHECK, false, "보기가 겹침");

    private static final BizWritingDto WRITING = new BizWritingDto(List.of("설명 문장"), List.of("1. 요구 하나", "2. 요구 둘"),
            List.of(new BizDraftDto.DocDraft("자료/보고서.pdf", List.of("# 보고서\n본문 가"))), "후속");
    private static final BizQuestionsDto QUESTIONS = new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q1", "문항 문구", List.of("1", "2"))));

    private static TaskFixResultDto result(String verdict, double cost) {
        return new TaskFixResultDto(verdict, List.of("사유"), List.of(), List.of(), List.of(), List.of(), 0, cost, false);
    }

    private static GenFixService service(TaskFixAgentService agent, String mode) {
        return new GenFixService(agent, mode, 0.6);
    }

    @Test
    @DisplayName("스위치: 기본 rewrite 는 꺼짐, agent 는 비개발만 켜진다")
    void enabledOnlyForBizAgent() {
        assertThat(service(null, "rewrite").enabled("BIZ")).isFalse();
        assertThat(service(null, "agent").enabled("BIZ")).isTrue();
        assertThat(service(null, "agent").enabled("DEV")).isFalse();
    }

    @Test
    @DisplayName("고칠 수 있는 글 지적만 있으면 고칠 수 있고, 함정, 정답 키, 설계도 쪽 지적이 하나라도 섞이면 못 고친다")
    void fixableOnlyTextFindings() {
        assertThat(GenFixService.fixable(List.of(TEXT_FAIL, DATE_FAIL))).isTrue();
        assertThat(GenFixService.fixable(List.of(TEXT_FAIL, TRAP_FAIL))).isFalse();
        assertThat(GenFixService.fixable(List.of(TEXT_FAIL, KEY_FAIL))).isFalse();
        assertThat(GenFixService.fixable(List.of(BLUEPRINT_FAIL))).isFalse();
        assertThat(GenFixService.fixable(List.of())).isFalse();
    }

    @Test
    @DisplayName("지적 옮기기: 날짜 검사는 DATE, 나머지는 글 다시 쓰기이고 검사 이름과 상세가 설명에 든다")
    void findingKinds() {
        List<TaskFixFindingDto> f = GenFixService.findings(List.of(DATE_FAIL, TEXT_FAIL));
        assertThat(f).extracting(TaskFixFindingDto::kind).containsExactly(FixKindDto.DATE, FixKindDto.REWRITE);
        assertThat(f.get(1).description()).contains(TaskPipelineService.DUPLICATE_CHECK).contains("같은 문장이 두 번 나옴");
    }

    @Test
    @DisplayName("사본 만들기와 되돌려 쓰기: 설명, 요구사항, 문항, 문서 쪽 글이 오가고 후속 질문과 보기는 그대로다")
    void copyRoundTrip() {
        TaskFixTaskDto task = GenFixService.toTask("generated", WRITING, QUESTIONS);
        assertThat(task.docs()).extracting(TaskFixDocDto::path).containsExactly("description", "requirements", "question:Q1", "자료/보고서.pdf");
        assertThat(GenFixService.applyWriting(WRITING, task)).isEqualTo(WRITING);
        assertThat(GenFixService.applyQuestions(QUESTIONS, task)).isEqualTo(QUESTIONS);

        List<TaskFixDocDto> edited = new ArrayList<>(task.docs());
        edited.set(0, edited.get(0).withPages(List.of("고친 설명")));
        edited.set(2, edited.get(2).withPages(List.of("고친 문항")));
        edited.set(3, edited.get(3).withPages(List.of("# 보고서\n본문 나")));
        TaskFixTaskDto fixed = task.withDocs(edited);

        BizWritingDto w = GenFixService.applyWriting(WRITING, fixed);
        assertThat(w.description()).containsExactly("고친 설명");
        assertThat(w.requirements()).isEqualTo(WRITING.requirements());
        assertThat(w.documents().getFirst().pages()).containsExactly("# 보고서\n본문 나");
        assertThat(w.taskFollowUp()).isEqualTo("후속");
        BizQuestionsDto q = GenFixService.applyQuestions(QUESTIONS, fixed);
        assertThat(q.questions().getFirst().content()).isEqualTo("고친 문항");
        assertThat(q.questions().getFirst().choices()).containsExactly("1", "2");
    }

    @Test
    @DisplayName("고칠 수 있는 지적만 있으면 에이전트를 돌리고, 공개 후보면 고친 사본을 돌려주며 비용 상한은 남은 비용과 설정 중 작은 쪽이다")
    void agentFixesTextFindings() {
        var agent = mock(TaskFixAgentService.class);
        TaskFixTaskDto task = GenFixService.toTask("generated", WRITING, QUESTIONS);
        when(agent.runWithCopy(any(), any(), any())).thenReturn(new TaskFixRunDto(result(TaskFixResultDto.PUBLISH, 0.12), task));

        var a = service(agent, "agent").attempt(task, List.of(TEXT_FAIL), 0.3);

        assertThat(a.fixed()).isSameAs(task);
        assertThat(a.costUsd()).isEqualTo(0.12);
        assertThat(a.record()).containsEntry("outcome", "fixed");
        verify(agent).runWithCopy(any(), any(), org.mockito.ArgumentMatchers.argThat(o -> o.agentMaxCostUsd() == 0.3));
    }

    @Test
    @DisplayName("못 고치는 지적(함정, 정답 키)이 있거나 남은 비용이 모자라면 에이전트를 부르지 않고 다시 쓰기로 넘긴다")
    void agentNotCalledForUnfixable() {
        var agent = mock(TaskFixAgentService.class);
        TaskFixTaskDto task = GenFixService.toTask("generated", WRITING, QUESTIONS);
        var svc = service(agent, "agent");

        assertThat(svc.attempt(task, List.of(TEXT_FAIL, TRAP_FAIL), 0.5)).isNull();
        assertThat(svc.attempt(task, List.of(KEY_FAIL), 0.5)).isNull();
        assertThat(svc.attempt(task, List.of(TEXT_FAIL), 0.01)).isNull();
        verify(agent, never()).runWithCopy(any(), any(), any());
    }

    @Test
    @DisplayName("에이전트가 공개 안 함이라 하거나 예외로 실패하면 고친 글 없이 쓴 비용만 돌려주고 다시 쓰기로 넘긴다")
    void agentFailureHandedOver() {
        var agent = mock(TaskFixAgentService.class);
        TaskFixTaskDto task = GenFixService.toTask("generated", WRITING, QUESTIONS);
        var svc = service(agent, "agent");

        when(agent.runWithCopy(any(), any(), any())).thenReturn(new TaskFixRunDto(result(TaskFixResultDto.HIDE, 0.2), task));
        var hidden = svc.attempt(task, List.of(TEXT_FAIL), 0.5);
        assertThat(hidden.fixed()).isNull();
        assertThat(hidden.costUsd()).isEqualTo(0.2);
        assertThat(hidden.record()).containsEntry("outcome", "handedOver");

        when(agent.runWithCopy(any(), any(), any())).thenThrow(new IllegalStateException("모델 오류"));
        var failed = svc.attempt(task, List.of(TEXT_FAIL), 0.5);
        assertThat(failed.fixed()).isNull();
        assertThat(failed.costUsd()).isZero();
        assertThat(failed.record()).containsEntry("outcome", "handedOver");
    }

    // ---- 생성기 루프 ----

    /** 처음 글은 실패하는 글(BAD)이고, 에이전트 수정이 주는 결과를 정해 둘 수 있는 가짜 실행 */
    static class FixRun extends TaskReviewLoopTest.FakeRun {
        final GenFixOutcomeDto<DevDraftDto> outcome;
        int fixCalls;
        double budgetSeen;

        FixRun(List<DevDraftDto> drafts, GenFixOutcomeDto<DevDraftDto> outcome) {
            super(drafts);
            this.outcome = outcome;
        }

        @Override
        public GenFixOutcomeDto<DevDraftDto> fixWithAgent(List<GenCheckResultDto> failed, double budgetUsd, GenFixService fixer) {
            fixCalls++;
            budgetSeen = budgetUsd;
            return outcome;
        }
    }

    private static DevDraftDto draft(String line) {
        return TaskGenFixtures.edit(TaskGenFixtures.good(), b -> b.description(List.of("쿠폰 두 장을 쓰면 결제 금액이 이상합니다.", line)));
    }

    private static TaskReviewLoopTest.Harness harness(FixRun run) {
        var h = new TaskReviewLoopTest.Harness(new TaskPipelineServiceTest.StageAi().add(com.pair.domain.taskgen.dto.ReviewResultDto.class, new com.pair.domain.taskgen.dto.ReviewResultDto(List.of()))
                .add(com.pair.domain.taskgen.dto.AltSolutionDto.class, new com.pair.domain.taskgen.dto.AltSolutionDto(List.of())), run, "EXEC");
        h.setGenFix(mock(GenFixService.class));
        return h;
    }

    @Test
    @DisplayName("에이전트가 고치면 단계를 다시 만들지 않고 같은 검사를 다시 돌려 통과한다. 비용과 결과가 report 에 남는다")
    void agentFixSkipsRewrite() {
        var fixed = new GenFixOutcomeDto<>(draft("확인하세요."), 0.1, Map.of("outcome", "fixed"));
        var run = new FixRun(List.of(draft("EXEC")), fixed);
        var h = harness(run);

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(o.passed()).isTrue();
        assertThat(run.fixCalls).isEqualTo(1);
        assertThat(run.redos).isEmpty();
        assertThat(h.report.details().get("agentFix")).asList().hasSize(1);
        assertThat(h.report.details()).containsEntry("agentFixUsd", 0.1);
        assertThat(run.budgetSeen).isPositive();
    }

    @Test
    @DisplayName("에이전트가 못 고치면 기존 다시 쓰기로 넘어가고, 에이전트에 쓴 비용도 report 에 남는다. 에이전트는 시도마다 한 번만 부른다")
    void agentHandsOverToRewrite() {
        var handed = new GenFixOutcomeDto<DevDraftDto>(null, 0.2, Map.of("outcome", "handedOver"));
        var run = new FixRun(List.of(draft("EXEC"), draft("확인하세요.")), handed);
        var h = harness(run);

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(o.passed()).isTrue();
        assertThat(run.fixCalls).isEqualTo(1);
        assertThat(run.redos).hasSize(1);
        assertThat(h.report.details()).containsEntry("agentFixUsd", 0.2);
    }

    @Test
    @DisplayName("에이전트를 안 돌렸으면(못 고치는 지적, 스위치 꺼짐) 지금과 똑같이 다시 쓰고 report 에 에이전트 기록이 없다")
    void notAttemptedKeepsOldFlow() {
        var run = new FixRun(List.of(draft("EXEC"), draft("확인하세요.")), null);
        var h = harness(run);

        var o = h.generate(TaskGenFixtures.form(), 1, s -> {});

        assertThat(o.passed()).isTrue();
        assertThat(run.redos).hasSize(1);
        assertThat(h.report.details()).doesNotContainKey("agentFix");
    }
}
