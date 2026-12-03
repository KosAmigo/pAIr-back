package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 문장 시작 반복: 걸린 문장만 코드가 찾아 고쳐 쓰고(사실 문장은 그대로), 날짜로 시작한 줄은 반복으로 세지 않는다 */
class BizSentenceFixServiceTest {

    private static final String FACT = "콘텐츠파트는 9월 필수 과정 대상자를 120명으로 확정함.";
    private static final List<String> PAGE = List.of(String.join("\n",
            "## 2. 논의 내용",
            "- " + FACT,
            "- 콘텐츠파트는 모바일 수강 화면의 안내 문구를 고치기로 함.",
            "- 콘텐츠파트는 이수 확인 메일 발송 일정을 다음 주로 옮김.",
            "- 콘텐츠파트는 부서별 이수 현황표 양식을 새로 만들기로 함.",
            "- 콘텐츠파트는 미이수자 안내 대상을 부서장에게 다시 알림."));

    @Test
    void 같은_시작어_문장_중_사실이_아닌_것만_골라_두_개만_남게_고친다() {
        var targets = BizSentenceFixService.targets(PAGE, List.of(FACT));
        assertThat(targets).hasSize(3).doesNotContainKey(FACT);
        assertThat(targets.values()).allSatisfy(v -> assertThat(v).contains("콘텐츠파트"));
    }

    @Test
    void 사실_문장만으로_반복이면_고칠_수_없다() {
        List<String> facts = List.of(PAGE.getFirst().split("\n")).stream().filter(l -> l.startsWith("- ")).map(l -> l.substring(2)).toList();
        assertThat(BizSentenceFixService.targets(PAGE, facts)).isNull();
    }

    @Test
    void 숫자가_바뀌거나_피할_시작어로_다시_시작한_고침은_넣지_않고_나머지로_반복이_풀린다() {
        var targets = BizSentenceFixService.targets(PAGE, List.of(FACT));
        var fix = new BizSentenceFixDto(List.of(
                new BizSentenceFixDto.Fix("콘텐츠파트는 미이수자 안내 대상을 부서장에게 다시 알림.", "미이수자 안내 대상은 부서장에게 다시 알림."),
                new BizSentenceFixDto.Fix("콘텐츠파트는 부서별 이수 현황표 양식을 새로 만들기로 함.", "부서별 이수 현황표는 양식을 새로 만들기로 함."),
                new BizSentenceFixDto.Fix("콘텐츠파트는 이수 확인 메일 발송 일정을 다음 주로 옮김.", "콘텐츠파트 메일 발송은 2회로 나눔.")));
        List<String> out = BizSentenceFixService.apply(PAGE, fix, targets);
        assertThat(out.getFirst()).contains("미이수자 안내 대상은 부서장에게").contains("부서별 이수 현황표는").contains("이수 확인 메일 발송 일정을 다음 주로").contains(FACT);
        assertThat(BizCheckService.shapeProblem(out)).isNull(); // 남은 "콘텐츠파트" 시작 문장은 3개
    }

    @Test
    void 사실이_이미_두_번_쓰는_시작어는_작성_입력에_알린다() {
        var b = TaskPipelineServiceTest.bizBlueprint();
        var facts = List.of(new BlueprintDto.Fact(FACT, "자료/운영 메모.pdf"), new BlueprintDto.Fact("콘텐츠파트는 10월 과정 일정을 2주 앞당김.", "자료/운영 메모.pdf"));
        var b2 = BizLengthServiceTest.bp(b.docs(), b.neededFiles(), b.fillers());
        var withFacts = new com.pair.domain.taskgen.dto.BizBlueprintDto(b2.title(), b2.summary(), b2.code(), b2.category(), b2.competencies(), b2.scenario(), facts,
                List.of(), b2.judgments(), b2.trapKeywords(), b2.conclusion(), b2.tables(), b2.figures(), b2.docs(), b2.questionPlan(), List.of(), b2.neededFiles(), b2.fillers()).toBlueprint();
        assertThat(BizSentenceFixService.factOpeningsLine(withFacts, "자료/운영 메모.pdf")).contains("\"콘텐츠파트\" 2번");
        assertThat(BizSentenceFixService.factOpeningsLine(withFacts, "자료/검토 안내.pdf")).isEmpty();
    }

    @Test
    void 작성_재시도가_문장_시작_반복뿐이면_걸린_문장만_고치고_문서를_다시_쓰지_않는다() {
        String[] s = {"점검팀은 방문 기록 묶음을 다시 정리했다.", "점검팀은 지점별 확인 순서를 새로 정했다.", "점검팀은 회신 양식의 항목 이름을 바꿨다.", "점검팀은 다음 점검 대상 목록을 공유했다."};
        var ai = new TaskPipelineServiceTest.StageAi().add(BlueprintDto.class, TaskPipelineServiceTest.bizBlueprint())
                .add(com.pair.domain.taskgen.dto.BizWritingDto.class, TaskPipelineServiceTest.bizWriting(" " + String.join(" ", s)))
                .add(com.pair.domain.taskgen.dto.BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions()).add(com.pair.domain.taskgen.dto.BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer())
                .add(BizSentenceFixDto.class, new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(s[2], "회신 양식은 항목 이름을 바꿨다."), new BizSentenceFixDto.Fix(s[3], "다음 점검 대상 목록은 지점과 공유했다."))));
        var run = new BizPipelineService(ai, new com.pair.global.config.TaskGenProperties(null, null, null, null, null))
                .start(new com.pair.domain.taskgen.dto.TaskGenRequest("BIZ", "캠페인 검토", "지표 정의 차이", "SELF", 20));
        run.create(x -> {});

        // 쓴 직후 걸린 문장만 고쳐 쓴다(문서를 다시 쓰지 않음)
        assertThat(ai.order).contains(BizSentenceFixDto.class);
        assertThat(run.checks()).filteredOn(c -> c.name().equals(BizCheckService.SHAPE)).allSatisfy(c -> assertThat(c.ok()).as(c.detail()).isTrue());
    }

    @Test
    void 고친_뒤에도_문장_시작_반복이_남으면_실패가_아니라_경고다() {
        var doc = new com.pair.domain.taskgen.dto.BizDraftDto.DocDraft("자료/검토 안내.pdf", PAGE);
        var r = BizCheckService.shapeCheck(List.of(doc), p -> null);
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(com.pair.domain.taskgen.dto.GenCheckResultDto.WARN);
        assertThat(r.needsRegeneration()).isFalse();
        // 긴 문단 같은 모양 문제는 그대로 실패
        var longDoc = new com.pair.domain.taskgen.dto.BizDraftDto.DocDraft("자료/검토 안내.pdf", List.of("- " + "가".repeat(400)));
        assertThat(BizCheckService.shapeCheck(List.of(longDoc), p -> null).needsRegeneration()).isTrue();
    }

    @Test
    void 사건_없이_항목만_나열한_문장은_사실이_아닌_것만_골라_고치고_숫자가_바뀌면_넣지_않는다() {
        String text = "고객경험팀은 환불 처리를 안건으로 다뤘다.\n상담 품질은 이번 점검 범위에 포함됐다.\n이 기록은 접수, 확인, 처리 항목으로 구성됐다.\n응대 지연은 검토 항목에 포함되었다.\n3월 12일 김서연 대리가 취소 건을 분리해 정산표에 올렸다.";
        var targets = BizSentenceFixService.emptyTargets(text, List.of("응대 지연은 검토 항목에 포함되었다."));
        assertThat(targets).hasSize(3).doesNotContainKey("응대 지연은 검토 항목에 포함되었다.");
        assertThat(BizSentenceFixService.emptyTargets("3월 12일 김서연 대리가 취소 건을 분리해 정산표에 올렸다.", List.of())).isEmpty();
    }

    @Test
    void 날짜와_조사로_시작한_기록_줄은_다음_낱말로_센다() {
        List<String> page = List.of(String.join("\n",
                "- 2026-03-05에 접수된 협력사 과정 명단을 부서별로 나눔.",
                "- 2026-03-12에 모바일 수강 오류 문의 3건을 확인함.",
                "- 2026년 3월 19일 이수 확인 메일 발송을 마침.",
                "- 10월 과정은 대상자 안내 문구를 바꿔 다시 올림.",
                "- 2026.03.26. 부서장 회의에서 이수율 공유 일정을 정함."));
        assertThat(BizCheckService.shapeProblem(page)).isNull();
        assertThat(BizCheckService.openings(page)).extracting(BizCheckService.Opening::subject).contains("접수된", "모바일", "이수", "과정", "부서장");
        assertThat(BizCheckService.leadingDateStripped("2026-03-05")).isEqualTo("2026-03-05");
    }
}
