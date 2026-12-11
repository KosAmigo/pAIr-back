package com.pair.domain.taskgen.service;

import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentResultDto;
import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.ReviewToolService;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.config.TaskReviewProperties;

/**
 * 일관성 검수(C1~C3)를 읽기 전용 도구를 쓰는 에이전트가 한다(설계 pAIr-docs 설계/과제_검수_에이전트.md). 큰 흐름은 파이프라인이 쥐고 이 칸 하나만 맡는다.
 * 모델·추론 강도·출력 한도는 품질 게이트 review 단계 설정을 따른다(만든 회사와 다른 회사). 후처리는 코드가 한다:
 * 두 인용이 글자 그대로 있어야 하고, 함정 근거 문장과 겹치면 버린다. 어떤 경우에도 예외를 던지지 않는다(실패는 decided=false)
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ConsistencyAgentService {

    static final String AGENT = "review-consistency";
    /** 비개발 판정 기준(PDF 는 쪽 단위라 같은 대상인지부터 가려야 한다) */
    static final String BIZ_RULE = "[Same-subject rule] Two values that refer to the same subject (same item, event, person, account) over the same period but show different numbers or dates are a contradiction (C2). "
            + "Do not skip a date pair as 'another event' just because the dates differ: first check whether the surrounding words name the same event or item. If they do, report it. "
            + "The pair list shows about 200 characters on each side: decide from it first and read a page only when the subject is still unclear. "
            + "A pair marked [LIKELY SAME SUBJECT] whose texts both give the same item, event or person with different values is a real contradiction: report it. "
            + "If the subjects or periods differ (another month, another row, a running total versus a monthly value), or a planted flaw explains it, skip it.";

    /** 두 곳을 한 인용 칸에 이을 때 쓰는 구분 */
    static final String JOIN = " ↔ ";

    /** decided 가 아니면 reason 이 못 한 이유. dropped 는 인용이 글에 없거나 함정 근거와 겹쳐 버린 지적 수 */
    public record Result(boolean decided, String reason, List<Violation> violations, int dropped, long inputTokens, long outputTokens, int steps, int toolCalls,
            long millis, Long runId, String model, String effort) {}

    private final AgentRunnerService runner;
    private final AgentDefinitionService definitions;
    private final TaskGenProperties props;
    private final TaskReviewProperties review;
    private final ConsistencyPairService pairs;

    public String mode(boolean dev) {
        return review.consistencyMode(dev);
    }

    public Result run(boolean dev, BlueprintDto bp, ReviewMaterialDto material) {
        return review.usesPairs(dev) ? pairs.run(dev, bp, material) : runAgent(dev, bp, material);
    }

    /** 도구 루프 에이전트로 돈다(평가에서 설정과 상관없이 이 방식을 고를 때도 쓴다) */
    public Result runAgent(boolean dev, BlueprintDto bp, ReviewMaterialDto material) {
        TaskGenProperties.Stage stage = props.stage(dev, "REVIEW");
        TaskGenProperties.Stage cfg = new TaskGenProperties.Stage(review.agentModel(dev), stage.effort(), stage.maxTokens());
        try {
            AgentDefinitionDto base = definitions.get(AGENT);
            AgentDefinitionDto def = new AgentDefinitionDto(base.name(), cfg.model(), cfg.effort(), cfg.maxTokens(), base.tools(), base.budget(), base.verdictSchema(), base.systemPrompt(), base.toolsets());
            AgentResultDto r = runner.run(def, input(bp, material, dev), new AgentRunnerService.RunOptions(ReviewToolService.tools(material), null, null, null, null).withToolsets(ReviewToolService.TOOLSETS));
            if (!r.decided()) return new Result(false, r.reason(), List.of(), 0, r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis(), r.runId(), cfg.model(), cfg.effort());
            List<Violation> kept = checked(r.verdict(), material, bp);
            return new Result(true, null, kept, r.verdict().path("violations").size() - kept.size(), r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis(), r.runId(), cfg.model(), cfg.effort());
        } catch (RuntimeException e) {
            log.warn("일관성 에이전트 실패: {}", e.toString());
            return new Result(false, "agent failed: " + e.getMessage(), List.of(), 0, 0, 0, 0, 0, 0, null, cfg.model(), cfg.effort());
        }
    }

    /**
     * 품질 게이트 결과. 에이전트가 확정한 모순이 있으면 실패(글 단계를 다시 쓴다. 시작 코드, 테스트 파일을 가리키면 시작 코드 단계).
     * 판정하지 못했거나(오류, 예산 초과) 위반이 없으면 통과: 이 게이트가 생성을 멈추게 하면 안 된다
     */
    static GenCheckResultDto gateResult(Result r) {
        String name = TaskPipelineService.CONSISTENCY_GATE;
        if (!r.decided()) return new GenCheckResultDto(name, true, "판정하지 못해 통과로 둠(" + r.reason() + ")", GenCheckResultDto.INFO);
        if (r.violations().isEmpty()) return new GenCheckResultDto(name, true, "위반 없음");
        boolean code = r.violations().stream().anyMatch(v -> v.location() != null && (v.location().contains("src/") || v.location().contains("test/")));
        return new GenCheckResultDto(name, false, TaskReviewService.describe(r.violations())).withStages(code ? "CODE" : "WRITING");
    }

    /** 첫 글: 파일 목록(경로, 크기)과 상황, 의도한 결함·판단 지점. 본문은 도구로 연다 */
    static String input(BlueprintDto bp, ReviewMaterialDto material) {
        return input(bp, material, true);
    }

    /** 개발은 그대로. 비개발은 후보의 앞뒤 글을 넓히고 같은 대상 표시를 붙이며, 판정 기준을 한 줄 더한다 */
    static String input(BlueprintDto bp, ReviewMaterialDto material, boolean dev) {
        StringBuilder sb = new StringBuilder("[Files] (path, size)\n").append(ReviewToolService.list(material)).append('\n');
        if (bp != null) sb.append('\n').append("[상황] ").append(bp.scenario()).append('\n').append(TaskReviewService.intended(bp));
        if (!dev) sb.append('\n').append(BIZ_RULE).append('\n');
        sb.append('\n').append(ConsistencyCandidateService.section(material, !dev));
        sb.append("\nCheck the candidate pairs above first, then find contradictions with the tools, then call submit_verdict.");
        return sb.toString();
    }

    /**
     * 판정의 지적을 검사해 남긴다: 두 인용이 해당 파일에 글자 그대로(공백·대소문자 무시) 있고 서로 다른 글이어야 한다.
     * C2 는 어느 한쪽이라도 함정 근거 문장과 겹치면 버린다(withoutFlawEvidence 와 같은 규칙)
     */
    static List<Violation> checked(JsonNode verdict, ReviewMaterialDto material, BlueprintDto bp) {
        List<Violation> kept = new ArrayList<>();
        for (JsonNode v : verdict.path("violations")) {
            JsonNode a = v.path("a"), b = v.path("b");
            if (!quoted(material, a) || !quoted(material, b)) continue;
            if (GenTextService.squash(a.path("quote").asText()).equals(GenTextService.squash(b.path("quote").asText()))) continue;
            String item = v.path("item").asText();
            Violation va = new Violation(item, a.path("quote").asText(), place(a), v.path("why").asText());
            Violation vb = new Violation(item, b.path("quote").asText(), place(b), v.path("why").asText());
            if (TaskReviewService.withoutFlawEvidence(List.of(va), bp).isEmpty() || TaskReviewService.withoutFlawEvidence(List.of(vb), bp).isEmpty()) continue;
            kept.add(new Violation(item, va.quote() + JOIN + vb.quote(), va.location() + JOIN + vb.location(), v.path("why").asText()));
        }
        return kept;
    }

    private static boolean quoted(ReviewMaterialDto material, JsonNode at) {
        String text = material.text(at.path("path").asText().strip());
        String quote = GenTextService.squash(at.path("quote").asText());
        return text != null && !quote.isEmpty() && GenTextService.squash(text).contains(quote);
    }

    private static String place(JsonNode at) {
        return at.path("path").asText() + ":" + at.path("line").asInt();
    }
}
