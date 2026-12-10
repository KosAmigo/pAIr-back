package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto.Artifact;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출력 비교형 업무 자료: 형태 조합 고르기, 설계도 검사(근거 나누기, 헷갈리는 자료), 작성 결과 검사 */
class ArtifactServiceTest {

    private static final List<String> KINDS = List.of(ArtifactService.ISSUE, ArtifactService.MEETING, ArtifactService.POLICY_DOC);

    private static DevOutputBlueprintDto plan() {
        return OutputTaskFixtures.blueprint();
    }

    private static BlueprintDto bp(DevOutputBlueprintDto o) {
        return BlueprintService.normalized(o.toBlueprint(), false);
    }

    /** facts 의 place 를 바꾼 설계도: text 가 같은 사실을 path 로 옮긴다 */
    private static BlueprintDto moved(BlueprintDto b, String textStart, String path) {
        List<BlueprintDto.Fact> facts = b.facts().stream().map(f -> f.text().startsWith(textStart) ? new BlueprintDto.Fact(f.text(), path) : f).toList();
        return b.withPlan(facts, b.docs(), b.neededFiles(), b.fillers());
    }

    private static DevOutputBlueprintDto withArtifacts(DevOutputBlueprintDto o, List<Artifact> artifacts) {
        return new DevOutputBlueprintDto(o.title(), o.summary(), o.code(), o.category(), o.competencies(), o.scenario(), o.api(), o.facts(), o.flaws(), o.judgments(),
                o.trapKeywords(), o.commandList(), o.cases(), o.neededFiles(), o.fillers(), artifacts);
    }

    @Test
    @DisplayName("형태 조합: 과제마다 서로 다른 2~3가지, 로그와 데이터만 있는 조합은 없고, 여러 조합이 나온다")
    void picksTwoOrThreeDifferentKinds() {
        List<String> before = ArtifactService.forcedKinds;
        ArtifactService.forcedKinds = null;
        try {
            Set<Set<String>> combos = new HashSet<>();
            for (int seed = 0; seed < 300; seed++) {
                List<String> kinds = ArtifactService.pickKinds(new Random(seed));
                assertThat(kinds).hasSizeBetween(2, 3).doesNotHaveDuplicates().isSubsetOf(ArtifactService.KINDS);
                assertThat(kinds).as("seed " + seed).containsAnyOf(ArtifactService.ISSUE, ArtifactService.POLICY_DOC, ArtifactService.MEETING, ArtifactService.CHANGELOG);
                combos.add(new HashSet<>(kinds));
            }
            assertThat(combos.size()).isGreaterThan(8);
        } finally {
            ArtifactService.forcedKinds = before;
        }
    }

    @Test
    @DisplayName("판단 지점 틀: 설계도 입력에도 코드가 고른 틀이 들어가고, 틀 목록은 정책 변경 요청, 사고 보고, 감사 지적, 인수 메모를 포함하며 확신 없음 말투는 없다")
    void judgmentFrameReachesBlueprint() {
        String style = ArtifactService.JUDGMENT_STYLES.get(2);
        var names = new ArtifactService.Names(java.util.Map.of("issue", "issues/ISSUE-9.md"), "03-12", style);
        assertThat(ArtifactService.blueprintLine(List.of("issue"), names)).contains("Judgment frame chosen by code", style);
        assertThat(ArtifactService.blueprintLine(List.of("issue"), ArtifactService.Names.NONE)).doesNotContain("Judgment frame");
        String all = String.join("\n", ArtifactService.JUDGMENT_STYLES);
        assertThat(all).contains("policy change request", "incident report", "audit finding", "handover memo").doesNotContain("unsure");
        assertThat(ArtifactService.JUDGMENT_STYLES).doesNotHaveDuplicates().hasSizeGreaterThanOrEqualTo(6);
    }

    @Test
    @DisplayName("경로 모양: 형태마다 현업 저장소 꼴이고 형태와 어긋나면 알아본다")
    void pathShapes() {
        assertThat(ArtifactService.kindOf("issues/ISSUE-142.md")).isEqualTo(ArtifactService.ISSUE);
        assertThat(ArtifactService.kindOf("logs/2026-06-orders.log")).isEqualTo(ArtifactService.LOG);
        assertThat(ArtifactService.kindOf("data/settlement-2026-06.csv")).isEqualTo(ArtifactService.DATA_CSV);
        assertThat(ArtifactService.kindOf("docs/support-policy.md")).isEqualTo(ArtifactService.POLICY_DOC);
        assertThat(ArtifactService.kindOf("docs/meeting-0612.md")).isEqualTo(ArtifactService.MEETING);
        assertThat(ArtifactService.kindOf("CHANGELOG.md")).isEqualTo(ArtifactService.CHANGELOG);
        assertThat(ArtifactService.kindOf("NOTES.md")).isNull();
        assertThat(ArtifactService.kindOf("src/order/OrderCheckout.java")).isNull();
    }

    @Test
    @DisplayName("좋은 예 설계도: 근거가 서로 다른 근거 자료 두 곳에 나뉘고 헷갈리는 자료가 있어 설계도 검사를 통과한다")
    void exampleBlueprintIsAccepted() {
        DevOutputBlueprintDto o = plan();
        assertThat(ArtifactService.problems(o, bp(o), KINDS, true)).isEmpty();
        assertThat(ArtifactService.evidencePaths(bp(o))).containsExactlyInAnyOrder("issues/ISSUE-142.md", "docs/meeting-0612.md");
        // 사실 자리는 NOTES.md 가 아니라 자료 경로다
        assertThat(bp(o).facts()).extracting(BlueprintDto.Fact::place).doesNotContain("notes");
    }

    @Test
    @DisplayName("근거 나누기: 결함 근거와 가르는 사례의 근거가 한 자료에 몰리면 설계도 실패, 두 자료에 나뉘면 통과")
    void evidenceMustBeSplit() {
        DevOutputBlueprintDto o = plan();
        BlueprintDto crowded = moved(bp(o), "박준호:", "issues/ISSUE-142.md");
        assertThat(ArtifactService.trapFactProblems(crowded)).singleElement().asString().contains("한 자료에 있습니다", "issues/ISSUE-142.md");
        assertThat(ArtifactService.problems(o, crowded, KINDS, true)).anyMatch(p -> p.contains("한 자료에 있습니다"));
        assertThat(ArtifactService.trapFactProblems(bp(o))).isEmpty();
    }

    @Test
    @DisplayName("근거 나누기 부분 수정: 한 자료에 몰린 근거를 코드가 다른 근거 자료로 옮긴다")
    void crowdedEvidenceIsSpreadByCode() {
        DevOutputBlueprintDto o = plan();
        BlueprintDto crowded = moved(bp(o), "박준호:", "issues/ISSUE-142.md");
        BlueprintDto fixed = ArtifactService.spreadTrapFacts(crowded);
        assertThat(ArtifactService.trapFactProblems(fixed)).isEmpty();
        assertThat(fixed.facts().stream().filter(f -> f.text().startsWith("박준호:")).map(BlueprintDto.Fact::place)).containsExactly("docs/meeting-0612.md");
        BlueprintDto fine = bp(o);
        assertThat(ArtifactService.spreadTrapFacts(fine)).isSameAs(fine);
    }

    @Test
    @DisplayName("근거 문장이 설명 자리나 헷갈리는 자료에 있으면 실패")
    void evidenceMustLiveInEvidenceArtifacts() {
        DevOutputBlueprintDto o = plan();
        BlueprintDto inDescription = moved(bp(o), "김서연:", BlueprintService.DESCRIPTION);
        assertThat(ArtifactService.trapFactProblems(inDescription)).anyMatch(p -> p.contains("근거 자료(role=EVIDENCE)에 있지 않습니다"));
        BlueprintDto inConfusing = moved(bp(o), "김서연:", "docs/reward-policy-2025.md");
        assertThat(ArtifactService.trapFactProblems(inConfusing)).anyMatch(p -> p.contains("근거 자료(role=EVIDENCE)에 있지 않습니다"));
    }

    @Test
    @DisplayName("헷갈리는 자료 1개 이상, 근거 자료 2개 이상, 고른 형태와 경로 모양을 지켜야 한다")
    void roleKindAndPathRules() {
        DevOutputBlueprintDto o = plan();
        List<Artifact> noConfusing = o.artifactList().stream().map(a -> new Artifact(a.path(), a.kind(), ArtifactService.CONFUSING.equals(a.role()) ? ArtifactService.BACKGROUND : a.role())).toList();
        DevOutputBlueprintDto none = withArtifacts(o, noConfusing);
        assertThat(ArtifactService.problems(none, bp(none), KINDS, true)).anyMatch(p -> p.contains("헷갈리는 자료"));

        List<Artifact> oneEvidence = o.artifactList().stream().map(a -> new Artifact(a.path(), a.kind(), "docs/meeting-0612.md".equals(a.path()) ? ArtifactService.BACKGROUND : a.role())).toList();
        DevOutputBlueprintDto single = withArtifacts(o, oneEvidence);
        assertThat(ArtifactService.problems(single, bp(single), KINDS, true)).anyMatch(p -> p.contains("근거 자료(role=EVIDENCE)가 1개"));

        // 코드가 고르지 않은 형태, 형태와 맞지 않는 경로, 겹치는 경로
        List<Artifact> wrong = new ArrayList<>(o.artifactList());
        wrong.set(2, new Artifact("logs/orders.log", ArtifactService.LOG, ArtifactService.CONFUSING));
        wrong.add(new Artifact("docs/Meeting_0612.md", ArtifactService.MEETING, ArtifactService.BACKGROUND));
        DevOutputBlueprintDto bad = withArtifacts(o, wrong);
        List<String> problems = ArtifactService.problems(bad, bp(bad), KINDS, true);
        assertThat(problems).anyMatch(p -> p.contains("코드가 고른 형태"));
        assertThat(problems).anyMatch(p -> p.contains("경로 모양이 아닙니다"));
        assertThat(problems).anyMatch(p -> p.contains("코드가 고른 형태 POLICY_DOC 의 업무 자료가 없습니다"));

        DevOutputBlueprintDto few = withArtifacts(o, o.artifactList().subList(0, 2));
        assertThat(ArtifactService.problems(few, bp(few), KINDS, true)).anyMatch(p -> p.contains("3~4개여야"));
    }

    @Test
    @DisplayName("neededFiles 에 근거 자료가 없으면 실패하고, 옛 NOTES 자리 사실은 자료 경로가 아니라고 알린다")
    void neededAndPlaces() {
        DevOutputBlueprintDto o = plan();
        BlueprintDto b = bp(o);
        BlueprintDto noNeeded = b.withPlan(b.facts(), b.docs(), List.of("src/order/OrderCheckout.java", "src/order/RewardPolicy.java"), b.fillers());
        assertThat(ArtifactService.problems(o, noNeeded, KINDS, true)).anyMatch(p -> p.contains("neededFiles 에 없습니다"));
        List<BlueprintDto.Fact> facts = new ArrayList<>(b.facts());
        facts.add(new BlueprintDto.Fact("옛 자리 사실", "notes"));
        BlueprintDto oldPlace = b.withPlan(facts, b.docs(), b.neededFiles(), b.fillers());
        assertThat(ArtifactService.problems(o, oldPlace, KINDS, true)).anyMatch(p -> p.contains("\"notes\" 는 쓰지 않습니다"));
    }

    @Test
    @DisplayName("작성 결과 경로는 설계도 artifacts 와 일치한다: 계획 밖 경로와 빈 글은 버린다")
    void writingPathsFollowThePlan() {
        DevOutputBlueprintDto o = plan();
        DevWritingDto w = OutputTaskFixtures.writing();
        List<DevWritingDto.Artifact> mixed = new ArrayList<>(w.artifactList());
        mixed.add(new DevWritingDto.Artifact("NOTES.md", "계획에 없는 메모"));
        mixed.add(new DevWritingDto.Artifact("issues/ISSUE-142.md", "같은 경로 두 번째"));
        DevWritingDto raw = new DevWritingDto(w.description(), w.requirements(), "남은 메모", w.taskFollowUp(), mixed);
        assertThat(ArtifactService.sanitized(o, raw)).extracting(DevWritingDto.Artifact::path).containsExactly("issues/ISSUE-142.md", "docs/meeting-0612.md", "docs/reward-policy-2025.md");
        assertThat(ArtifactService.sanitized(o, raw).getFirst().content()).doesNotContain("같은 경로 두 번째");
        assertThat(ArtifactService.pathsOf(o)).containsExactlyInAnyOrderElementsOf(w.artifactList().stream().map(DevWritingDto.Artifact::path).collect(Collectors.toList()));
    }

    @Test
    @DisplayName("작성 결과 검사: 틀을 갖추고 사실이 자기 자리에 그대로 있으면 통과, 사실이 빠지거나 틀이 어긋나면 작성 단계만 다시")
    void writtenCheck() {
        DevOutputBlueprintDto o = plan();
        BlueprintDto b = bp(o);
        DevWritingDto w = OutputTaskFixtures.writing();
        assertThat(ArtifactService.writtenCheck(o, b, w).ok()).isTrue();

        // 사실이 빠진 이슈
        DevWritingDto noFact = replaced(w, "issues/ISSUE-142.md", "# ISSUE-142: 문의\n상태: 처리 중\n\n**박서현** (06-12 09:40): 접수했습니다. 확인해 보겠습니다.\n**박서현** (06-12 09:50): 다른 건과 같은 원인인지 보겠습니다.\n");
        GenCheckResultDto missing = ArtifactService.writtenCheck(o, b, noFact);
        assertThat(missing.ok()).isFalse();
        assertThat(missing.detail()).contains("issues/ISSUE-142.md", "사실이 그대로 없음");
        assertThat(missing.stages()).containsExactly("WRITING");

        // 이슈 틀(제목 줄)이 아닌 글
        DevWritingDto noTitle = replaced(w, "issues/ISSUE-142.md", "김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.\n이하늘: 30,000원 주문에 적립금 1,200원을 쓴 고객의 결제 금액은 28,800원이었어요.\n둘째 줄\n셋째 줄\n넷째 줄 입니다 길이를 채웁니다 길이를 채웁니다");
        assertThat(ArtifactService.writtenCheck(o, b, noTitle).detail()).contains("이슈는");

        // 자료가 아예 없음
        DevWritingDto none = new DevWritingDto(w.description(), w.requirements(), "", w.taskFollowUp(), List.of());
        assertThat(ArtifactService.writtenCheck(o, b, none).detail()).contains("글이 없거나 너무 짧습니다");

        // 헷갈리는 자료에 결함 근거 문장이 새면 안 된다
        DevWritingDto leaked = replaced(w, "docs/reward-policy-2025.md", OutputTaskFixtures.POLICY_DOC + "\n## 3. 사례\n김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.\n");
        assertThat(ArtifactService.writtenCheck(o, b, leaked).detail()).contains("근거 자료가 아닌데 결함 근거 문장이 들어 있음");
    }

    @Test
    @DisplayName("형태별 틀: 로그는 시각이 있는 줄, 데이터는 칸 수가 같은 행, 변경 이력은 버전, 회의록은 안건")
    void formsByKind() {
        String log = "2026-06-12 14:03:11 INFO  [reward] 주문 ORD-7781 적립 완료\n2026-06-12 14:03:12 INFO  [reward] 주문 ORD-7782 적립 완료\n2026-06-12 14:05:40 WARN  [reward] 지급 지연\n"
                + "2026-06-12 14:06:01 INFO  [reward] 주문 ORD-7784 적립 완료\n2026-06-12 14:07:22 ERROR [reward] 재시도 한도\n";
        assertThat(ArtifactService.formProblem(ArtifactService.LOG, log)).isNull();
        assertThat(ArtifactService.formProblem(ArtifactService.LOG, "메모 한 줄\n둘째 줄\n셋째 줄\n넷째 줄\n다섯째 줄\n")).isNotNull();

        String csv = "order_id,amount,points\nORD-1,12345,120\nORD-2,9990,90\nORD-3,5050,50\nORD-4,700,0\n";
        assertThat(ArtifactService.formProblem(ArtifactService.DATA_CSV, csv)).isNull();
        assertThat(ArtifactService.formProblem(ArtifactService.DATA_CSV, csv + "ORD-5,1,2,3\n")).contains("칸 수가");
        assertThat(ArtifactService.formProblem(ArtifactService.DATA_CSV, "그냥 글\n둘째\n셋째\n넷째\n다섯째\n")).isNotNull();

        assertThat(ArtifactService.formProblem(ArtifactService.CHANGELOG, "# 변경 이력\n\n## v1.4.2 (2026-06-03)\n- 수정: 적립금 반올림\n")).isNull();
        assertThat(ArtifactService.formProblem(ArtifactService.CHANGELOG, "그냥 글")).isNotNull();
        assertThat(ArtifactService.formProblem(ArtifactService.MEETING, "# 회의\n\n## 안건\n- 적립금\n")).isNull();
        assertThat(ArtifactService.formProblem(ArtifactService.MEETING, "# 회의\n\n내용\n")).isNotNull();
        assertThat(ArtifactService.formProblem(ArtifactService.POLICY_DOC, "# 정책\n\n## 1. 지급\n1.1 규정\n")).isNull();
    }

    @Test
    @DisplayName("프롬프트 줄: 설계도 입력에는 고른 형태와 역할 규칙, 작성 입력에는 자료마다 경로·형태·역할이 있다")
    void promptLines() {
        String blueprintLine = ArtifactService.blueprintLine(KINDS);
        assertThat(blueprintLine).contains("ISSUE", "MEETING", "POLICY_DOC", "EVIDENCE", "CONFUSING", "two DIFFERENT EVIDENCE artifacts").doesNotContain("NOTES.md\n");
        String writingLine = ArtifactService.writingLine(plan().artifactList());
        assertThat(writingLine).contains("issues/ISSUE-142.md (ISSUE, EVIDENCE)", "docs/meeting-0612.md (MEETING, EVIDENCE)", "docs/reward-policy-2025.md (POLICY_DOC, CONFUSING)",
                "leave `notes` as an empty string");
    }

    private static DevWritingDto replaced(DevWritingDto w, String path, String content) {
        List<DevWritingDto.Artifact> list = w.artifactList().stream().map(a -> a.path().equals(path) ? new DevWritingDto.Artifact(path, content) : a).toList();
        return new DevWritingDto(w.description(), w.requirements(), "", w.taskFollowUp(), list);
    }
}
