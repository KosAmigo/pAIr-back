package com.pair.domain.grader.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.pair.domain.scoring.service.RubricService;
import com.pair.domain.scoring.service.RubricService.Check;

/**
 * 체크 항목 구성과 배점은 고정이고, hint 와 공통 프롬프트만 바꾼다.
 * points 는 기록용으로 남지만 채점에는 코드(RubricService)의 배점을 쓴다.
 *
 * @param checks 체크 키(RubricService.key) → 판정 기준과 배점
 */
public record PromptVersionStateDto(String id, String name, String note, Instant createdAt, String parent,
                            String judgeSystem, Map<String, CheckPrompt> checks) {

    /** 옛 감점식 버전("사용 안 함"으로 보인다). 지난 채점 기록이 참조해 지우지 않고, 채점에는 쓰지 않는다 */
    @com.fasterxml.jackson.annotation.JsonProperty("legacy")
    public boolean legacy() {
        return com.pair.domain.scoring.service.ScoringPromptService.isLegacy(judgeSystem);
    }

    /** hint: 판정 체크의 판정 기준 문장(자동 체크는 null). points: 감점(단위 감점이면 1개당). */
    public record CheckPrompt(String hint, int points) {}

    /** 버전에 없는 체크는 코드 기본값을 쓴다. */
    public List<Check> apply(List<Check> base) {
        List<Check> out = new ArrayList<>();
        for (Check c : base) {
            CheckPrompt p = checks == null ? null : checks.get(RubricService.key(c));
            if (p == null) {
                out.add(c);
                continue;
            }
            int points = c.points();
            String hint = c.method() == RubricService.Method.JUDGE && p.hint() != null && !p.hint().isBlank() ? p.hint() : c.judgeHint();
            out.add(new Check(c.code(), c.item(), c.track(), c.method(), points, c.label(), hint));
        }
        return out;
    }
}
