package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import lombok.extern.slf4j.Slf4j;

import com.pair.infra.ai.ModelClient;

/**
 * 만든 요약, 코칭 문장이 체크 판정 결과와 모순되는지 값싼 모델로 한 번 더 확인한다
 * (예: 점수를 받은 C1 을 "검증을 안 했다"고 쓴 문장). 모순 문장이 나오면 호출한 쪽이 다시 만들거나 그 문장을 뺀다.
 * 확인 호출이 실패하면 모순 없음으로 본다(문장 만들기가 채점을 막지 않는 것과 같은 원칙).
 */
@Slf4j
public final class NarrativeGuardService {

    private NarrativeGuardService() {
    }

    /** id 는 호출한 쪽이 문장을 되찾는 열쇠(예: delegation.practice.1) */
    public record Sentence(String id, String text) {}

    public record Contradiction(String id, String reason) {}

    public record GuardOutput(List<Contradiction> contradictions) {}

    static final String SYSTEM = """
            당신은 AI 활용 역량 평가 리포트의 검수자입니다. 입력으로 체크별 판정 사실과 번호가 붙은 문장들을 받습니다.
            문장이 사실과 분명히 어긋나는 것만 골라 JSON 으로 답하세요.
            어긋나는 경우:
            - 상태가 AWARDED 또는 PASSED 인 체크의 행동을 안 했거나 부족했거나 실수였다고 쓴 문장
            - 상태가 NOT_SHOWN 또는 DEDUCTED 인 체크의 행동을 잘했다고 쓴 문장
            - 판정하지 않은(SKIPPED) 체크를 잘했다, 못했다고 단정한 문장
            - 입력에 없는 사실(없는 턴 번호, 없는 파일, 없는 행동)을 지어낸 문장
            어긋나지 않는 경우(고르지 마세요): 일반적인 조언, 다음에 해 볼 행동 제안, 사실과 겹치지 않는 표현.
            contradictions 에는 어긋난 문장의 id 와 이유(어떤 체크와 왜 어긋나는지, 한 문장)만 넣고, 없으면 빈 목록입니다.
            """;

    /** 사실과 어긋난 문장. 확인 호출이 실패하거나 형식이 틀리면 빈 목록 */
    public static List<Contradiction> find(ModelClient models, String model, String facts, List<Sentence> sentences) {
        if (sentences.isEmpty()) return List.of();
        try {
            StringBuilder user = new StringBuilder(facts).append("\n[검수할 문장]\n");
            for (Sentence s : sentences) user.append(s.id()).append(": ").append(s.text()).append("\n");
            ModelClient.Result<GuardOutput> r = models.json(model, SYSTEM, null, user.toString(), GuardOutput.class, 800, null, ModelClient.CacheHint.OFF);
            if (r == null || r.value() == null || r.value().contradictions() == null) return List.of();
            Set<String> known = new HashSet<>();
            sentences.forEach(s -> known.add(s.id()));
            List<Contradiction> out = new ArrayList<>();
            for (Contradiction c : r.value().contradictions()) {
                if (c != null && c.id() != null && known.contains(c.id())) out.add(c);
            }
            return out;
        } catch (RuntimeException e) {
            log.warn("문장 검수에 실패해 그대로 둡니다: {}", e.toString());
            return List.of();
        }
    }

    /**
     * @param result 마지막으로 만든 결과(다시 만들었으면 두 번째)
     * @param remaining 마지막 결과에서도 사실과 어긋난 문장. 호출한 쪽이 그 문장을 뺀다
     * @param regenerated 어긋난 문장이 있어 한 번 다시 만들었는지
     * @param tokens 문장을 만든 호출의 토큰 합 {입력, 출력, 캐시 읽기}. 검수 호출은 포함하지 않는다
     */
    public record Checked<T>(ModelClient.Result<T> result, List<Contradiction> remaining, boolean regenerated, long[] tokens) {
        private Object[] parts() {
            return new Object[] {result, remaining, regenerated, tokens};
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Checked<?> other && java.util.Arrays.deepEquals(parts(), other.parts());
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.deepHashCode(parts());
        }

        @Override
        public String toString() {
            return "Checked" + java.util.Arrays.deepToString(parts());
        }
    }

    /**
     * 문장을 만들고(call) 검수한 뒤, 어긋난 문장이 있으면 그 이유를 덧붙여 한 번만 다시 만들어 다시 검수한다.
     * @param call 인자는 입력 뒤에 덧붙일 글(처음엔 빈 글)
     * @param sentencesOf 결과에서 검수할 문장(id 는 호출한 쪽이 되찾을 열쇠)
     */
    public static <T> Checked<T> generate(ModelClient models, String model, String facts,
                                          java.util.function.Function<String, ModelClient.Result<T>> call,
                                          java.util.function.Function<T, List<Sentence>> sentencesOf) {
        ModelClient.Result<T> first = call.apply("");
        long[] tokens = {first.inputTokens(), first.outputTokens(), first.cachedInputTokens()};
        if (first.value() == null) return new Checked<>(first, List.of(), false, tokens);
        List<Sentence> firstSentences = sentencesOf.apply(first.value());
        List<Contradiction> found = find(models, model, facts, firstSentences);
        if (found.isEmpty()) return new Checked<>(first, List.of(), false, tokens);
        log.info("문장 {}개가 체크 결과와 어긋나 한 번 다시 만듭니다", found.size());
        ModelClient.Result<T> second;
        try {
            second = call.apply(retryNote(found, firstSentences));
        } catch (RuntimeException e) {
            log.warn("다시 만들지 못해 어긋난 문장만 뺍니다: {}", e.toString());
            return new Checked<>(first, found, true, tokens);
        }
        tokens[0] += second.inputTokens();
        tokens[1] += second.outputTokens();
        tokens[2] += second.cachedInputTokens();
        if (second.value() == null) return new Checked<>(first, found, true, tokens);
        return new Checked<>(second, find(models, model, facts, sentencesOf.apply(second.value())), true, tokens);
    }

    /** 다시 만들 때 모델에게 덧붙이는 말: 어떤 문장이 왜 사실과 달랐는지 */
    public static String retryNote(List<Contradiction> found, List<Sentence> sentences) {
        StringBuilder sb = new StringBuilder("\n[이전에 만든 문장 중 사실과 어긋난 것 — 같은 실수를 하지 말고 다시 만드세요]\n");
        for (Contradiction c : found) {
            String text = sentences.stream().filter(s -> s.id().equals(c.id())).map(Sentence::text).findFirst().orElse("");
            sb.append("- \"").append(text).append("\": ").append(c.reason()).append("\n");
        }
        return sb.toString();
    }
}
