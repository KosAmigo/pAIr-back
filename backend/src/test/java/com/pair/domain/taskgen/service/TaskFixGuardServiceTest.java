package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 다시 쓰기 안전망: 틀 라벨, 머리 정보, 소제목 */
class TaskFixGuardServiceTest {

    private static final String HEAD = "문서 종류: 회의록\n회사명: 대성상사\n문서번호: 채널-2026-1\n작성일: 2026-10-02\n작성 부서: 채널관리팀";
    private static final String BODY = "## 1. 요약\n한현우가 2026-10-01 조회 경로를 확인함. 서 대리, 마감 카드를 지목함.\n\n## 2. 논의\n입고 전표 12건을 대조함.";

    @Test
    @DisplayName("머리 정보 줄은 떼어 모델에게 안 주고, 다시 쓴 뒤 그대로 붙인다")
    void headIsSplitAndAttached() {
        var split = TaskFixGuardService.split(List.of(HEAD + "\n\n" + BODY, "둘째 쪽"));
        assertThat(split.head()).isEqualTo(HEAD);
        assertThat(split.body().getFirst()).startsWith("## 1. 요약").doesNotContain("회사명");
        assertThat(split.body()).hasSize(2);
        assertThat(TaskFixGuardService.attach(split.head(), split.body()).getFirst()).isEqualTo(HEAD + "\n\n" + split.body().getFirst());
        assertThat(TaskFixGuardService.split(List.of("머리 정보 없는 글")).head()).isEmpty();
    }

    @Test
    @DisplayName("틀 라벨이 남은 글, 머리 정보가 바뀐 글, 소제목이 없어진 글은 거절한다")
    void badRewritesAreRejected() {
        List<String> before = List.of(HEAD + "\n\n" + BODY);
        assertThat(TaskFixGuardService.problem(before, before)).isNull();
        assertThat(TaskFixGuardService.problem(before, List.of(HEAD + "\n\n[문제 수정 결과]\n" + BODY))).contains("라벨");
        assertThat(TaskFixGuardService.problem(before, List.of(HEAD + "\n\n(수정본)\n" + BODY))).contains("라벨");
        assertThat(TaskFixGuardService.problem(before, List.of(BODY))).contains("머리 정보");
        assertThat(TaskFixGuardService.problem(before, List.of(HEAD + "\n\n## 1. 요약\n본문만 남음."))).contains("소제목");
        assertThat(TaskFixGuardService.problem(before, List.of(HEAD + "\n\n## 0. 개요\n새 글\n\n" + BODY))).isNull();
    }

    @Test
    @DisplayName("날짜 지적이 없는 다시 쓰기는 작성일과 기한을 건드리지 않는다")
    void rewriteLeavesDatesAlone() {
        String head = "문서 종류: 보고서\n회사명: 대성상사\n문서번호: 상품-2026-1111\n작성일: 2026-10-09\n작성 부서: 상품지원팀";
        String body = "## 1. 요약\n마감 대조에서는 2026-10-22 강예린 주임이 제출본을 확인함. 서 대리, 확인함.";
        var task = new TaskFixTaskDto("t", "BIZ", List.of(new TaskFixDocDto("자료/상품지원팀 진열 품의 보고서.pdf", "", "보고서", List.of(head + "\n\n" + body))), Map.of(), List.of(), List.of());
        var finding = new TaskFixFindingDto(FixKindDto.REWRITE, "상품지원팀 진열 품의 보고서.pdf", "호칭을 지운다", Map.of());
        TaskFixRewriteService fake = (i, t) -> new TaskFixRewriteService.Rewritten(body.replace(" 서 대리,", ""), 0.01);
        var r = new TaskFixWorkflowService(new TaskFixCheckService(List.of()), fake).run(task, List.of(finding), null);
        assertThat(r.changes().getFirst().after()).contains("작성일: 2026-10-09").doesNotContain("서 대리");
    }

    @Test
    @DisplayName("워크플로: 모델은 머리 정보 없는 본문만 받고, 라벨을 남긴 글은 거절해 원본을 둔다")
    void workflowUsesGuard() {
        var original = new TaskFixDocDto("자료/채널관리팀 회의록.pdf", "", "회의록", List.of(HEAD + "\n\n" + BODY));
        var task = new TaskFixTaskDto("t", "BIZ", List.of(original), Map.of(), List.of(), List.of());
        var finding = new TaskFixFindingDto(FixKindDto.REWRITE, "채널관리팀 회의록.pdf", "호칭을 지운다", Map.of());
        var seen = new java.util.ArrayList<String>();
        TaskFixRewriteService good = (i, t) -> {
            seen.add(t);
            return new TaskFixRewriteService.Rewritten(BODY.replace(" 서 대리,", ""), 0.01);
        };
        var ok = new TaskFixWorkflowService(new TaskFixCheckService(List.of()), good).run(task, List.of(finding), null);
        assertThat(seen.getFirst()).doesNotContain("회사명").startsWith("## 1. 요약");
        assertThat(ok.changes().getFirst().after()).startsWith(HEAD).doesNotContain("서 대리");
        assertThat(ok.findings().getFirst().status()).isEqualTo(TaskFixResultDto.FIXED);

        TaskFixRewriteService leaky = (i, t) -> new TaskFixRewriteService.Rewritten("[문제]에 해당하는 부분만 고친 글입니다.\n" + BODY.replace(" 서 대리,", ""), 0.01);
        var bad = new TaskFixWorkflowService(new TaskFixCheckService(List.of()), leaky).run(task, List.of(finding), null);
        assertThat(bad.changes()).isEmpty();
        assertThat(bad.findings().getFirst().status()).isEqualTo(TaskFixResultDto.UNFIXED);
        assertThat(bad.findings().getFirst().note()).contains("라벨");
    }
}
