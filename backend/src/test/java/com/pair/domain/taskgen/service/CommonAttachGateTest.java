package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.SoloAnswerDto;
import com.pair.domain.taskgen.service.OutputTaskFixtures.FakeRunner;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 흔한 첨부 풀이 품질 게이트(M3 보강): 처음 여는 클래스와 근거 자료 하나만 붙여 한 번에 풀게 했을 때 숨은 사례가 모두 통과하면 실패 */
class CommonAttachGateTest {

    /** 정해 둔 답을 돌려주고 받은 질문을 기록하는 가짜 모델 */
    private static final class ScriptedAi implements TaskGenAiService {
        final List<String> prompts = new ArrayList<>();
        final List<List<FileDraft>> answers = new ArrayList<>();
        boolean fail;

        @Override
        @SuppressWarnings("unchecked")
        public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
            prompts.add(user);
            if (fail) throw new IllegalStateException("모델 호출 실패");
            List<FileDraft> files = answers.isEmpty() ? List.of() : answers.removeFirst();
            return new Output<>((T) new SoloAnswerDto(files), 100, 50);
        }
    }

    private static final List<FileDraft> SOLVED = List.of(new FileDraft("src/order/OrderCheckout.java", OutputTaskFixtures.CHECKOUT_FIXED),
            new FileDraft("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY_FIXED));
    /** 기능만 구현하고 결함(합계 반올림)은 지나친 풀이 */
    private static final List<FileDraft> MISSED = List.of(new FileDraft("src/order/OrderCheckout.java", OutputTaskFixtures.CHECKOUT_FIXED));

    private final FakeRunner runner = new FakeRunner();
    private final DevDraftDto d = OutputCheckServiceTest.draft(runner);
    private final ScriptedAi ai = new ScriptedAi();
    private final TaskGenProperties props = new TaskGenProperties(null, null, null, null, null, null, null, null, true, null, 1);
    private final SoloSolveService solo = new SoloSolveService(ai, props, pair(), runner);

    private static PairProperties pair() {
        return new PairProperties(null, new PairProperties.Assistant("openai", "gpt-6-luna", 8000, "low", 40, 1000, "시스템 문구"), null, null, null, null, null);
    }

    private static BlueprintDto bp() {
        return BlueprintService.normalized(OutputTaskFixtures.blueprint().toBlueprint(), false);
    }

    @Test
    @DisplayName("질문에는 과제 글, 처음 여는 클래스, 근거 자료 하나만 들어가고 다른 자료·정답 쪽은 들어가지 않는다")
    void attachesOnlyFirstClassAndOneArtifact() {
        ai.answers.add(MISSED);
        solo.commonAttach(d, "issues/ISSUE-142.md");
        String prompt = ai.prompts.getFirst();
        assertThat(prompt).contains("[파일 src/order/OrderCheckout.java]", "[파일 issues/ISSUE-142.md]", SoloSolveService.COMMON_REQUEST, "[요구사항]")
                .contains("김서연: 12,345원 상품 1개 주문은 적립금 120원")
                .doesNotContain("[파일 docs/meeting-0612.md]", "박준호: 9,990원", "[파일 src/order/RewardPolicy.java]", "required_1", "[파일 cases/");
        assertThat(SoloSolveService.firstClassPath(d)).isEqualTo("src/order/OrderCheckout.java");
    }

    @Test
    @DisplayName("한 번에 풀려 숨은 사례가 모두 통과하면 solved, 결함을 지나치면 solved 가 아니다(호출 실패와도 구분)")
    void solvedMissedAndError() {
        ai.answers.add(SOLVED);
        var solved = solo.commonAttach(d, "issues/ISSUE-142.md");
        assertThat(solved.solved()).isTrue();
        assertThat(solved.error()).isFalse();

        ai.answers.add(MISSED);
        var missed = solo.commonAttach(d, "docs/meeting-0612.md");
        assertThat(missed.solved()).isFalse();
        assertThat(missed.error()).isFalse();

        ai.fail = true;
        var failed = solo.commonAttach(d, "issues/ISSUE-142.md");
        assertThat(failed.error()).isTrue();
        assertThat(failed.solved()).isFalse();

        assertThat(solo.commonAttach(d, "issues/없는-자료.md").error()).isTrue();
    }

    @Test
    @DisplayName("풀렸을 때의 검사 결과는 실패이고 설계도부터(부분 수정) 다시 하며, 근거를 더 나누라는 말이 들어 있다")
    void solvedResultFailsAndRoutesToBlueprint() {
        ai.answers.add(SOLVED);
        var r = solo.commonAttach(d, "issues/ISSUE-142.md");
        GenCheckResultDto check = SoloSolveService.commonAttachSolved(List.of(r));
        assertThat(check.name()).isEqualTo(SoloSolveService.COMMON_ATTACH_NAME);
        assertThat(check.needsRegeneration()).isTrue();
        assertThat(check.stages()).containsExactly("BLUEPRINT");
        assertThat(check.detail()).contains("issues/ISSUE-142.md", "숨은 사례(required_)가 모두 통과", "한 단계 추론");
    }

    @Test
    @DisplayName("생성기 품질 게이트: 근거 자료 하나로 풀리면 실패(두 번째 호출 없음), 둘 다 못 풀면 통과(참고), 호출이 실패하면 경고로 통과")
    void generatorGate() {
        var gen = new DevTaskGeneratorService(null, props, runner, null, solo);

        ai.answers.add(SOLVED);
        List<GenCheckResultDto> failed = gen.lastChecks(OutputTaskFixtures.FORM, d, bp());
        assertThat(failed).singleElement().satisfies(c -> {
            assertThat(c.name()).isEqualTo(SoloSolveService.COMMON_ATTACH_NAME);
            assertThat(c.needsRegeneration()).isTrue();
        });
        assertThat(ai.prompts).as("하나라도 풀리면 더 부르지 않는다").hasSize(1);

        ai.prompts.clear();
        ai.answers.add(MISSED);
        ai.answers.add(MISSED);
        List<GenCheckResultDto> passed = gen.lastChecks(OutputTaskFixtures.FORM, d, bp());
        assertThat(passed).singleElement().satisfies(c -> {
            assertThat(c.ok()).isTrue();
            assertThat(c.level()).isEqualTo(GenCheckResultDto.INFO);
        });
        assertThat(ai.prompts).as("근거 자료마다 한 번씩, 최대 2번").hasSize(2);
        assertThat(ai.prompts.get(0)).contains("[파일 docs/meeting-0612.md]").doesNotContain("[파일 issues/ISSUE-142.md]");
        assertThat(ai.prompts.get(1)).contains("[파일 issues/ISSUE-142.md]").doesNotContain("[파일 docs/meeting-0612.md]");

        ai.fail = true;
        List<GenCheckResultDto> unknown = gen.lastChecks(OutputTaskFixtures.FORM, d, bp());
        assertThat(unknown).singleElement().satisfies(c -> {
            assertThat(c.ok()).isTrue();
            assertThat(c.level()).isEqualTo(GenCheckResultDto.WARN);
        });
    }

    @Test
    @DisplayName("근거 자료가 없거나 단독 풀이가 꺼져 있으면 품질 게이트를 건너뛴다")
    void skippedWhenNothingToTry() {
        TaskGenProperties soloOff = new TaskGenProperties(null, null, null, null, null, null, null, null, false, null, 1);
        var off = new DevTaskGeneratorService(null, soloOff, runner, null, new SoloSolveService(ai, soloOff, pair(), runner));
        assertThat(off.lastChecks(OutputTaskFixtures.FORM, d, bp())).isEmpty();
        var gen = new DevTaskGeneratorService(null, props, runner, null, solo);
        BlueprintDto noDocs = bp().withPlan(bp().facts(), List.of(), bp().neededFiles(), bp().fillers());
        assertThat(gen.lastChecks(OutputTaskFixtures.FORM, d, noDocs)).isEmpty();
        assertThat(ai.prompts).isEmpty();
    }
}
