package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 5차 검토 고치기: 필러 크기 균형(상한, 바닥, 순위 기준), 이슈 제목, Q8 한자음 숫자 ID, 근거 한 문장, 숫자 밀도, 시연 */
class DevReview5Test {

    @Test
    @DisplayName("5차 사례: shared-space 는 2,642 대 2,697(55자 차이)이라 허용 오차 안이고 work-monthly 276 대 614 는 여전히 가려진다")
    void rankCheckWithTolerance() {
        assertThat(FillerService.neededHiddenBySize(List.of(1460, 1521, 2643), List.of(2698, 4000, 10485))).isFalse();
        assertThat(FillerService.neededHiddenBySize(List.of(277), List.of(615, 2000))).isTrue();
        // 필러 하나가 필요한 클래스 사이에 끼면 가려지지 않는다(zone)
        assertThat(FillerService.neededHiddenBySize(List.of(1743, 2214), List.of(1572, 3000))).isFalse();
        // business-day: 필요 2,974 대 필러 최소 4,402 는 가려진다
        assertThat(FillerService.neededHiddenBySize(List.of(2018, 2054, 2974), List.of(4402, 5000))).isTrue();
    }

    @Test
    @DisplayName("필요한 클래스가 작으면(276자) 필러 바닥이 800이 아니라 0.9배라 작은 필러를 쓸 수 있다")
    void floorFollowsSmallNeededClass() {
        assertThat(FillerService.floorOf(276)).isEqualTo(248);
        assertThat(FillerService.floorOf(5000)).isEqualTo(800);
        List<String> paths = List.of("src/a/F1.java", "src/a/F2.java", "src/a/F3.java", "src/a/F4.java");
        Map<String, Integer> sizes = FillerService.devSizes(paths, List.of(276), 3000);
        assertThat(sizes.values().stream().min(Integer::compare).orElseThrow()).isLessThan(800).isGreaterThanOrEqualTo(248);
        assertThat(FillerService.smallTarget(List.of(276))).isEqualTo(270);
        assertThat(FillerService.smallTarget(List.of(2643))).isEqualTo(2520);
    }

    @Test
    @DisplayName("다시 쓰기 안내는 정확히 N자 안팎, 최대 1.2N자, 필드 2개 메서드 3개로 입력과 모순되지 않는다")
    void rewriteGuidanceMatchesInput() {
        String why = FillerService.sizeProblem(List.of(992, 1025), List.of(2154, 7357));
        assertThat(why).contains("1025", "2154", "980자 안팎", "1176자", "필드 2개", "메서드 3개").doesNotContain("이상");
    }

    @Test
    @DisplayName("작은 필러의 입력은 N자 이상이 아니라 정확히 N자 안팎과 최대 글자 수를 말하고 큰 필러는 이상을 쓴다")
    void smallFillerInputHasCap() {
        BlueprintDto bp = OutputTaskFixtures.blueprint().toBlueprint().withPlan(List.of(), List.of(), List.of("src/a/Need.java"),
                List.of(new BlueprintDto.Filler("src/a/Small.java", "작은 클래스", false), new BlueprintDto.Filler("src/a/Big.java", "큰 클래스", false)));
        Map<String, Integer> sizes = new LinkedHashMap<>();
        sizes.put("src/a/Small.java", 300);
        sizes.put("src/a/Big.java", 3000);
        List<String> in = FillerService.inputs(bp, sizes, "", null, Set.of("src/a/Small.java"));
        assertThat(in.get(0)).contains("정확히 300자 안팎", "최대 360자", "필드 2개, 메서드 3개").doesNotContain("300자 이상");
        assertThat(in.get(1)).contains("3000자 이상").doesNotContain("정확히");
    }

    @Test
    @DisplayName("가장 짧은 src 필러 두 개만 다시 쓸 대상으로 고른다(문서 필러는 제외)")
    void smallestSrcFillersOnly() {
        FillerDto f = new FillerDto(List.of(new FileDraft("src/a/A.java", "a".repeat(900)), new FileDraft("src/a/B.java", "b".repeat(300)),
                new FileDraft("docs/x.md", "c".repeat(50)), new FileDraft("src/a/C.java", "c".repeat(500))));
        assertThat(FillerService.smallestSrc(f, 2)).containsExactly("src/a/B.java", "src/a/C.java");
        assertThat(FillerService.srcSizes(f)).containsExactly(900, 300, 500);
    }

    @Test
    @DisplayName("이슈 제목 번호는 파일 이름 번호로 맞추고 다른 글자와 다른 파일은 그대로 둔다")
    void issueTitleFollowsFileName() {
        assertThat(ArtifactService.withIssueTitle("issues/ISSUE-8461.md", "# ISSUE-142: 정산 오류\n상태: 열림")).isEqualTo("# ISSUE-8461: 정산 오류\n상태: 열림");
        assertThat(ArtifactService.withIssueTitle("issues/ISSUE-8461.md", "# 정산 오류\n본문 ISSUE-142")).isEqualTo("# 정산 오류\n본문 ISSUE-142");
        assertThat(ArtifactService.withIssueTitle("docs/meeting-0612.md", "# ISSUE-142: x")).isEqualTo("# ISSUE-142: x");
    }

    @Test
    @DisplayName("Q8: 한자음 숫자 ID(칠구일번, 팔일번, 수리기둘)는 걸리고 이번 같은 일반 낱말은 걸리지 않는다")
    void sinoKoreanNumberIds() {
        assertThat(OutputQualityService.badIdsInText("접수번호 칠구일번 건을 확인한다")).contains("칠구일번");
        assertThat(OutputQualityService.badIdsInText("팔일번과 팔이번은 같은 기기다")).contains("팔일번", "팔이번");
        assertThat(OutputQualityService.badIdsInText("기기번호 수리기칠, 수리기둘, 수리기셋")).contains("수리기둘", "수리기셋");
        assertThat(OutputQualityService.badIdsInText("이번 달 정산은 R-1042 와 ORD-7781 건을 포함한다")).isEmpty();
    }

    private static BlueprintDto withFlaw(String evidence) {
        BlueprintDto b = OutputTaskFixtures.blueprint().toBlueprint();
        BlueprintDto.Flaw f = new BlueprintDto.Flaw("영수증별 한도", "src/a/Need.java", evidence, "case_1");
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), List.of(f), b.judgments(),
                b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers(), b.exampleSetups(), b.exampleNote());
    }

    @Test
    @DisplayName("근거 한 문장에 입력과 결과 값이 함께 있으면 경고(5차 equipment CSV 한 행)이고 하나만 있으면 통과")
    void oneSentenceEvidenceWarns() {
        GenCheckResultDto warned = MaterialGateService.oneSentence(withFlaw("12000원과9000원 영수증 두 장, 지원액 19000원"));
        assertThat(warned.ok()).isFalse();
        assertThat(warned.needsRegeneration()).isFalse();
        assertThat(MaterialGateService.oneSentence(withFlaw("김서윤이 12000원 영수증을 처리했다")).ok()).isTrue();
    }

    @Test
    @DisplayName("필요한 문서의 숫자 밀도가 필러 중앙값의 2배를 넘으면 경고하고 비슷하면 통과한다")
    void densityReverseWarns() {
        BlueprintDto b = OutputTaskFixtures.blueprint().toBlueprint().withPlan(List.of(), List.of(), List.of("src/a/Need.java", "docs/need.md"),
                List.of(new BlueprintDto.Filler("docs/f1.md", "x", false), new BlueprintDto.Filler("docs/f2.md", "y", false), new BlueprintDto.Filler("docs/f3.md", "z", false)));
        String dense = "금액 123456원 4567건 ".repeat(40);
        String plain = "금액 12원 3건 처리 후 확인했다. ".repeat(40);
        Map<String, String> mats = new LinkedHashMap<>();
        mats.put("docs/need.md", dense);
        mats.put("docs/f1.md", plain);
        mats.put("docs/f2.md", plain);
        mats.put("docs/f3.md", plain);
        GenCheckResultDto warned = MaterialGateService.density(b, mats);
        assertThat(warned.ok()).isFalse();
        assertThat(warned.needsRegeneration()).isFalse();
        mats.put("docs/need.md", plain);
        assertThat(MaterialGateService.density(b, mats).ok()).isTrue();
    }

    @Test
    @DisplayName("설명과 업무 자료를 합쳐 사례의 입력 값과 기대 출력 값을 함께 주는 문장이 2개 이상이면 경고, 사실 문장은 세지 않는다")
    void artifactDemosCountSentencesWithResults() {
        OutputCaseDto c = new OutputCaseDto("required_1", "", false, "", "ADD 나무방 627000\nADD 물결방 410000\n", "나무방 12540\n");
        String art = "나무방 627000원과 물결방 410000원의 정산 결과 12540원이 나왔다. 물결방 410000원과 나무방 627000원은 12540원으로 나왔다. 오늘은 회의가 있었고 교정본 2부와 참석자 8명이었다.";
        GenCheckResultDto warned = OutputQualityService.artifactDemos(List.of(c), List.of("설명 문장이다."), art, List.of());
        assertThat(warned.ok()).isFalse();
        assertThat(warned.needsRegeneration()).isFalse();
        // 입력 값이 하나뿐인 문장은 시연이 아니다
        assertThat(OutputQualityService.artifactDemos(List.of(c), List.of("설명 문장이다."), "나무방 627000원 정산 결과 12540원이 나왔다. 물결방 410000원은 12540원이었다.", List.of()).ok()).isTrue();
        // 첫 두 문장이 설계도 사실이면 시연이 아니다
        List<BlueprintDto.Fact> facts = List.of(new BlueprintDto.Fact("나무방 627000원과 물결방 410000원의 정산 결과 12540원이 나왔다.", "docs/a.md"),
                new BlueprintDto.Fact("물결방 410000원과 나무방 627000원은 12540원으로 나왔다.", "docs/a.md"));
        assertThat(OutputQualityService.artifactDemos(List.of(c), List.of("설명 문장이다."), art, facts).ok()).isTrue();
    }

    @Test
    @DisplayName("출력 비교형은 다른 검사가 실패해도 단독 풀이를 돌리고(정답이 안 돌면 건너뜀), 옛 방식은 fail 이 있으면 건너뛴다")
    void soloRunsOnLastAttemptForOutputTasks() {
        var output = TaskGenFixtures.good().withOutput(new com.pair.domain.taskgen.dto.CommandListDto("OrderCheckout", "order.OrderCheckout", null, "order/order_checkout.h",
                "order/date.h", null, null, List.of(), List.of()), List.of(), List.of(), List.of());
        var other = new GenCheckResultDto("필러 크기 균형", false, "x");
        var notRunnable = new GenCheckResultDto(OutputCaseService.ANSWER_RUN_CHECK, false, "x");
        assertThat(DevTaskGeneratorService.soloSkipped(output, List.of(other))).isFalse();
        assertThat(DevTaskGeneratorService.soloSkipped(output, List.of(other, notRunnable))).isTrue();
        assertThat(DevTaskGeneratorService.soloSkipped(TaskGenFixtures.good(), List.of(other))).isTrue();
    }

    @Test
    @DisplayName("AI 단독 풀이가 보는 파일 목록에 글자 수가 없다")
    void soloPickPromptHidesSizes() {
        var files = List.of(new SoloLimitService.Material("src/a/A.java", "a".repeat(777)));
        String q = SoloLimitService.pickPrompt("[설명]\n과제", files, new com.pair.domain.task.dto.AiLimitsDto(10, 2, 1000));
        assertThat(q).contains("- src/a/A.java").doesNotContain("777").doesNotContain("글자 수)");
    }
}
