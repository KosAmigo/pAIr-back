package com.pair.domain.report.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.service.AgentTextService;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.exception.AttemptNotFoundException;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.scoring.service.AdditiveRubricService;
import com.pair.domain.scoring.service.RubricService;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.task.repository.TaskRepository;

/** 응시 하나의 리포트(저장된 채점 결과)와 과제에서 에이전트가 읽을 두 글을 만든다. DB 는 읽기만 한다 */
@Service
@RequiredArgsConstructor
public class ReportQaMaterialService {

    private final AttemptRepository attempts;
    private final AttemptReportRepository reports;
    private final TaskRepository tasks;
    private final TaskDefRepository defs;
    private final ObjectMapper json;

    public ReportQaMaterialDto load(long attemptId) {
        return load(attemptId, false);
    }

    /**
     * applicant 가 true 면 응시자 모드: 과제 글에서 채점 기준의 숨은 힌트(judgeHint)를 빼고, 숨은 자료(숨은 파일, 함정 설명, 힌트)는
     * hidden 에 따로 담는다(도구에는 안 나가고 출력 검사에만 쓴다)
     */
    @Transactional(readOnly = true)
    public ReportQaMaterialDto load(long attemptId, boolean applicant) {
        Attempt a = attempts.findById(attemptId).filter(x -> !x.isDeleted()).orElseThrow(() -> new AttemptNotFoundException("응시를 찾을 수 없습니다."));
        String report = reports.findById(attemptId).orElseThrow(() -> new AttemptNotFoundException("아직 채점된 리포트가 없습니다.")).getReport();
        Task t = tasks.findById(a.getTaskId()).orElseThrow(() -> new AttemptNotFoundException("과제를 찾을 수 없습니다."));
        try {
            String scores = scoresText(json.readTree(report));
            if (!applicant) return new ReportQaMaterialDto(scores, taskText(t, true));
            return new ReportQaMaterialDto(scores, taskText(t, false), true, hiddenTexts(t));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AttemptNotFoundException("리포트를 읽을 수 없습니다.");
        }
    }

    /** 리포트 JSON 에서 점수와 사유만 사람이 읽는 글로 줄인다(대화 기록, 토큰, 채점 호출 내역은 뺀다) */
    public static String scoresText(JsonNode r) {
        StringBuilder sb = new StringBuilder();
        sb.append("응시 ").append(r.path("attemptId").asText("?")).append(" / 과제 ").append(r.path("taskTitle").asText("")).append(" (").append(r.path("taskType").asText("")).append(")\n");
        sb.append("총점 ").append(r.path("total").asText("?")).append(" / ").append(r.path("max").asText("?")).append('\n');
        JsonNode result = r.path("result");
        if (!result.isMissingNode()) sb.append("결과 요약: ").append(result).append('\n');
        if (r.has("chatTurns")) sb.append("대화 턴 수 ").append(r.path("chatTurns").asText()).append(", 소요 ").append(r.path("durationSec").asText("?")).append("초\n");
        for (JsonNode item : r.path("items")) {
            sb.append("\n[항목 ").append(item.path("key").asText()).append("] ").append(item.path("name").asText()).append(' ').append(item.path("score").asText()).append('/').append(item.path("max").asText()).append('\n');
            for (JsonNode c : item.path("checks")) {
                sb.append("- ").append(c.path("code").asText()).append(' ').append(c.path("label").asText()).append(" | 상태 ").append(statusWord(c.path("status").asText()))
                        .append(" | 배점 ").append(c.path("points").asText()).append(" 받은 점수 ").append(c.path("earned").asText("0"));
                String reason = c.path("reason").asText("");
                if (!reason.isBlank()) sb.append(" | 사유: ").append(reason.replace('\n', ' '));
                if (c.path("evidence").isArray() && !c.path("evidence").isEmpty()) {
                    List<String> ev = new java.util.ArrayList<>();
                    c.path("evidence").forEach(e -> ev.add(e.asText()));
                    sb.append(" | 근거 ").append(String.join(", ", ev));
                }
                sb.append('\n');
            }
        }
        for (JsonNode n : r.path("notes")) sb.append("\n메모: ").append(n.asText().replace('\n', ' '));
        return cut(sb.toString().stripTrailing());
    }

    /** 체크 상태를 리포트 화면에서 쓰는 한국어로. 에이전트가 상태를 원문 그대로 답과 인용에 옮기므로 원문부터 한국어로 둔다 */
    static String statusWord(String status) {
        return switch (status) {
            case "AWARDED" -> "받음";
            case "NOT_SHOWN" -> "안 보임";
            case "PARTIAL" -> "일부 달성";
            case "DEDUCTED" -> "감점";
            case "PASSED" -> "통과";
            case "SKIPPED" -> "적용 안 함";
            case "NO_EVIDENCE" -> "근거 없음";
            case "SPLIT" -> "판정 엇갈림";
            default -> status;
        };
    }

    /** 과제 정보와 그 직군의 채점 기준표 */
    public static String taskText(Task t) {
        return taskText(t, true);
    }

    /** 실제 채점이 쓰는 가산식 기준표의 판정 힌트들(폐기된 감점식 기준표가 아니라) */
    static List<String> rubricHints(Task t) {
        return AdditiveRubricService.checksFor("DEV".equalsIgnoreCase(t.getTrack())).stream()
                .map(RubricService.Check::judgeHint).filter(h -> h != null && !h.isBlank()).toList();
    }

    /** 응시자에게 숨겨진 자료의 글들: 채점 기준의 숨은 힌트, 숨은 파일(숨은 사례, 기대 출력, 정답 키), 함정 설명 */
    private List<String> hiddenTexts(Task t) {
        List<String> out = new java.util.ArrayList<>(rubricHints(t));
        if (defs.has(t.getCode())) {
            out.addAll(defs.hiddenFiles(t.getCode()).values());
            String trap = defs.trapNotes(t.getCode());
            if (trap != null) out.add(trap);
        }
        return out.stream().filter(s -> s != null && !s.isBlank()).toList();
    }

    /** withHints 가 false 면 채점 기준표에서 숨은 힌트(judgeHint)를 뺀다(응시자 모드) */
    public static String taskText(Task t, boolean withHints) {
        boolean dev = "DEV".equalsIgnoreCase(t.getTrack());
        StringBuilder sb = new StringBuilder("과제 " + t.getCode() + ": " + t.getTitle() + "\n직군 " + t.getTrack() + ", 제한 시간 " + t.getTimeLimitMin() + "분\n");
        sb.append("\n[설명]\n").append(t.getDescription() == null ? "" : t.getDescription());
        sb.append("\n\n[요구사항]\n").append(t.getRequirements() == null ? "" : t.getRequirements());
        sb.append("\n\n[채점 기준표]\n");
        for (RubricService.Check c : AdditiveRubricService.checksFor(dev)) {
            sb.append(c.code()).append(' ').append(c.label()).append(" (배점 ").append(c.points()).append(")");
            if (withHints && c.judgeHint() != null && !c.judgeHint().isBlank()) sb.append(" 기준: ").append(c.judgeHint());
            sb.append('\n');
        }
        return cut(sb.toString().stripTrailing());
    }

    private static String cut(String s) {
        return s.length() <= ReportQaToolService.MAX_CHARS ? s : AgentTextService.clip(s, ReportQaToolService.MAX_CHARS);
    }
}
