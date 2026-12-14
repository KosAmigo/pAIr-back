package com.pair.domain.report.service;

import java.util.List;
import java.util.Locale;

import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.report.dto.ReportQaMaterialDto;

/**
 * 리포트 근거 질문 에이전트의 읽기 전용 도구 둘. 돌려주는 글이 곧 인용 확인의 원문이다(text() 와 같은 글).
 * 도구 출력은 러너가 24000자에서 자르므로 자료는 MAX_CHARS 안으로 미리 줄여 둔다(모델이 본 글과 확인하는 글이 같아야 한다)
 */
public final class ReportQaToolService {

    public static final String SCORES = "scores";
    public static final String TASK = "task";
    public static final List<String> TOOLSETS = List.of("report");
    public static final int MAX_CHARS = 20000;

    private static final String NO_ARGS = "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}";

    private ReportQaToolService() {
    }

    public static List<AgentToolDto> tools(ReportQaMaterialDto m) {
        return List.of(
                new AgentToolDto("read_scores",
                        "Read the scoring result of this attempt: total score, each scoring item with its score, and every check with its status, points, the reason the scorer gave and the evidence turns.",
                        NO_ARGS, a -> text(m, SCORES)),
                new AgentToolDto("read_task",
                        "Read the task given to the candidate: title, description, requirements and the scoring checklist for the task's track.",
                        NO_ARGS, a -> text(m, TASK)));
    }

    /** 출처 이름(scores, task)의 원문. 모르는 이름이면 null */
    public static String text(ReportQaMaterialDto m, String source) {
        String s = source == null ? "" : source.strip().toLowerCase(Locale.ROOT);
        return SCORES.equals(s) ? m.scores() : TASK.equals(s) ? m.task() : null;
    }

    /** 인용 비교용: 공백을 모두 없애고 소문자로 */
    public static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
