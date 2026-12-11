package com.pair.domain.taskgen.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.config.TaskReviewProperties;
import com.pair.infra.ai.ModelClient;

/**
 * 비개발 일관성 검수 방식 pairs: 읽기 도구 없이, 코드가 뽑은 후보 쌍(두 위치, 두 값, 양쪽 앞뒤 글 약 200자)을 모델에 한 번에 보내
 * 쌍마다 같은 대상인지, 모순인지 JSON 으로 받는다. 모순으로 판정한 쌍만 기존 C2 지적 형식(두 인용을 JOIN 으로 이음)으로 바꾼다.
 * 모델은 일관성 에이전트 모델 설정(비개발은 Sonnet), 추론 강도와 출력 한도는 review 단계 설정을 따른다. 어떤 경우에도 예외를 던지지 않는다
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ConsistencyPairService {

    static final String SYSTEM = """
            You check a task's source material for contradictions. You get numbered candidate pairs found by code: two places that mention similar words but show different numbers or dates.
            Most pairs are NOT contradictions. For EVERY pair, decide in this order:
            1. sameSubject: do both places refer to the very same subject (same item, event, person, account) over the same period (same month, same row, same version)? Read the surrounding words of both places.
            2. contradiction: true only if sameSubject is true AND the two values differ although they must be equal.
            Two places are the same subject when the words around both values name the same thing: the same amount, count, rate or deadline for the same item, person or event. Different source documents are NOT a reason for a different subject: one fact is often repeated in the task text (task/ files, questions, answer options) and in the materials, and the repeated value must match.
            Judge by what each value is about, not by where it sits. Examples of a contradiction: an answer option or a question states a figure that the material states differently under the same name; two documents give different values for the same deadline or amount of the same item.
            Not a contradiction: different schedules or items that merely look alike (document dates, meeting dates and task due dates of different documents), different periods or rows, a running total versus a monthly value, a plan versus an actual, or a figure versus a derived figure.
            Decide each pair on its own wording. Report a contradiction when the subject is clearly the same, and do not invent one when the wording points to different things.
            Answer every pair, with its id, a one-sentence reason in Korean, and nothing else.""";

    private static final int QUOTE_MAX = 400;

    record Answer(int id, boolean sameSubject, boolean contradiction, String reason) {}

    record Answers(List<Answer> answers) {}

    private final ModelClient ai;
    private final TaskGenProperties props;
    private final TaskReviewProperties review;

    public ConsistencyAgentService.Result run(boolean dev, BlueprintDto bp, ReviewMaterialDto material) {
        TaskGenProperties.Stage stage = props.stage(dev, "REVIEW");
        String model = review.agentModel(dev);
        long started = System.currentTimeMillis();
        try {
            List<ConsistencyCandidateService.Pair> pairs = ConsistencyCandidateService.pairs(material, ConsistencyCandidateService.WIDE_PAIRS, true);
            if (pairs.isEmpty()) return new ConsistencyAgentService.Result(true, null, List.of(), 0, 0, 0, 0, 0, 0, null, model, stage.effort());
            ModelClient.Result<Answers> r = ai.json(model, SYSTEM, input(pairs), Answers.class, stage.maxTokens(), stage.effort());
            List<Violation> kept = new ArrayList<>();
            int dropped = 0;
            for (Violation v : violations(pairs, r.value())) {
                if (TaskReviewService.withoutFlawEvidence(List.of(v), bp).isEmpty()) dropped++;
                else kept.add(v);
            }
            return new ConsistencyAgentService.Result(true, null, kept, dropped, r.inputTokens(), r.outputTokens(), 1, 0, System.currentTimeMillis() - started, null, model, stage.effort());
        } catch (RuntimeException e) {
            log.warn("일관성 쌍 판정 실패: {}", e.toString());
            return new ConsistencyAgentService.Result(false, "pairs failed: " + e.getMessage(), List.of(), 0, 0, 0, 0, 0, System.currentTimeMillis() - started, null, model, stage.effort());
        }
    }

    /** 쌍마다 번호, 두 값, 두 위치와 앞뒤 글을 적은 모델 입력 */
    static String input(List<ConsistencyCandidateService.Pair> pairs) {
        StringBuilder sb = new StringBuilder("[Candidate pairs] Answer all ").append(pairs.size()).append(" pairs.\n\n");
        int i = 1;
        for (var p : pairs) {
            sb.append(i++).append(". ").append(p.a().raw()).append(" vs ").append(p.b().raw()).append('\n')
                    .append("   a) ").append(p.a().path()).append(':').append(p.a().line()).append("| ").append(p.a().lineText().strip()).append('\n')
                    .append("   b) ").append(p.b().path()).append(':').append(p.b().line()).append("| ").append(p.b().lineText().strip()).append("\n\n");
        }
        return sb.toString();
    }

    /** 모순으로 판정한 쌍(같은 대상이라고도 답한 것만)을 지적으로 바꾼다. 모르는 번호와 중복 답은 버린다 */
    static List<Violation> violations(List<ConsistencyCandidateService.Pair> pairs, Answers answers) {
        List<Violation> out = new ArrayList<>();
        if (answers == null || answers.answers() == null) return out;
        Map<Integer, Boolean> seen = new HashMap<>();
        for (Answer a : answers.answers()) {
            if (a == null || a.id() < 1 || a.id() > pairs.size() || seen.put(a.id(), true) != null) continue;
            var p = pairs.get(a.id() - 1);
            log.debug("쌍 {} {} vs {}: sameSubject={} contradiction={} {}", a.id(), p.a().raw(), p.b().raw(), a.sameSubject(), a.contradiction(), a.reason());
            if (!a.contradiction() || !a.sameSubject()) continue;
            String qa = clip(p.a().lineText().strip()), qb = clip(p.b().lineText().strip());
            if (GenTextService.squash(qa).equals(GenTextService.squash(qb))) continue;
            out.add(new Violation("C2", qa + ConsistencyAgentService.JOIN + qb, p.a().path() + ":" + p.a().line() + ConsistencyAgentService.JOIN + p.b().path() + ":" + p.b().line(),
                    a.reason() == null ? "" : a.reason()));
        }
        return out;
    }

    private static String clip(String s) {
        return s.length() <= QUOTE_MAX ? s : s.substring(0, QUOTE_MAX);
    }
}
