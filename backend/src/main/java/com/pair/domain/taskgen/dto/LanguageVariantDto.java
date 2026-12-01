package com.pair.domain.taskgen.dto;

import java.util.List;
import java.util.Map;

/**
 * 한 언어판의 번역·검사 결과. draft 는 마지막 번역(검사를 통과했을 때만 저장한다), attempts 는 번역 횟수(첫 번역 포함),
 * problems 는 마지막 시도에서 통과하지 못한 검사(이름: 설명), log 는 시도마다의 결과(report.json 용)
 */
public record LanguageVariantDto(String language, boolean passed, int attempts, DevDraftDto draft, List<String> problems,
        List<Map<String, Object>> log) {

    /** report.json 의 details.languages 에 남길 요약(번역본 코드는 넣지 않는다) */
    public Map<String, Object> summary() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("status", passed ? "saved" : "dropped");
        m.put("attempts", attempts);
        m.put("problems", problems);
        m.put("log", log);
        return m;
    }
}
