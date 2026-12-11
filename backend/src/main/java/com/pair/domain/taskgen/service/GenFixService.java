package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixOptionsDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixRunDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 생성 중 품질 게이트가 떨어졌을 때, 워크플로가 그 단계 글을 통째로 다시 쓰는 대신 과제 수정 에이전트(TaskFixAgentService)가 사본에서 고치게 하는 자리.
 * 스위치: pair.taskgen.fix-mode.biz = rewrite(기본, 지금 그대로) 또는 agent. 개발 과제는 코드 지적을 에이전트가 못 고쳐 아직 쓰지 않는다.
 * 에이전트가 고칠 수 있는 지적(글 단계 WRITING, QUESTIONS 가 주인인 것)만 있을 때만 부르고, 정답 키, 숨은 사례, 함정, 새 사실, 풀이 지적이 하나라도 있으면
 * 부르지 않는다. 에이전트가 모두 고친 것(공개 후보)이 아니면 고친 글을 버리고 호출한 쪽이 기존 다시 쓰기로 넘어간다
 */
@Service
@Slf4j
public class GenFixService {

    public static final String MODE_REWRITE = "rewrite";
    public static final String MODE_AGENT = "agent";
    /** 남은 비용이 이보다 적으면 에이전트를 부르지 않는다($) */
    static final double MIN_BUDGET_USD = 0.08;
    private static final int DETAIL_CHARS = 700;

    /** 에이전트가 고칠 수 없는 검사: 답, 함정, 사실, 풀이 쪽 */
    private static final Set<String> NEVER = Set.of(BizCheckService.TRAP, BizCheckService.SOLVE, BizCheckService.TRAP_QUESTION, BizCheckService.HIDDEN_FLAW,
            BizCheckService.JUDGMENT, BizCheckService.CONCLUSION, BizCheckService.TRAP_REPEAT, TaskPipelineService.FACTS_CHECK, TaskPipelineService.BASIS_CHECK,
            TaskPipelineService.KEY_GATE, TaskPipelineService.BACKING_GATE, TaskPipelineService.ALT_GATE, BizNumbersService.NAME, BizSoloSolveService.NO_DATA_NAME,
            BizSoloSolveService.TRAP_DODGED_NAME);
    private static final Set<Stage> TEXT_STAGES = EnumSet.of(Stage.WRITING, Stage.QUESTIONS);

    private final TaskFixAgentService agent;
    private final String bizMode;
    private final double agentMaxCostUsd;

    public GenFixService(TaskFixAgentService agent, @Value("${pair.taskgen.fix-mode.biz:rewrite}") String bizMode,
            @Value("${pair.task-fix.agent.max-cost-usd:0.6}") double agentMaxCostUsd) {
        this.agent = agent;
        this.bizMode = bizMode;
        this.agentMaxCostUsd = agentMaxCostUsd;
    }

    /** 이 직군의 생성 중 수정 방식이 에이전트인가(지금은 비개발만) */
    public boolean enabled(String track) {
        return "BIZ".equals(track) && MODE_AGENT.equals(bizMode);
    }

    /** 실패한 검사가 모두 에이전트가 고칠 수 있는 글 지적인가 */
    static boolean fixable(List<GenCheckResultDto> failed) {
        return !failed.isEmpty() && failed.stream().allMatch(GenFixService::fixable);
    }

    private static boolean fixable(GenCheckResultDto c) {
        if (NEVER.contains(TaskPipelineService.canonicalName(c.name()))) return false;
        Set<Stage> owners = BizPipelineService.owners(c);
        return !owners.isEmpty() && TEXT_STAGES.containsAll(owners);
    }

    /** 실패한 검사를 에이전트가 읽는 지적으로 옮긴다: 날짜 검사는 DATE, 나머지는 글 다시 쓰기 */
    static List<TaskFixFindingDto> findings(List<GenCheckResultDto> failed) {
        List<TaskFixFindingDto> out = new ArrayList<>();
        for (GenCheckResultDto c : failed) {
            FixKindDto kind = BizDocDateGuardService.CHECK.equals(c.name()) ? FixKindDto.DATE : FixKindDto.REWRITE;
            String detail = c.detail() == null ? "" : c.detail();
            out.add(new TaskFixFindingDto(kind, "", c.name() + ": " + (detail.length() > DETAIL_CHARS ? detail.substring(0, DETAIL_CHARS) : detail), Map.of()));
        }
        return out;
    }

    /** 지금 글 단계 결과를 에이전트가 고치는 사본으로 옮긴다: 설명, 요구사항, 문항 문구, 문서 쪽 글 */
    static TaskFixTaskDto toTask(String code, BizWritingDto w, BizQuestionsDto q) {
        List<TaskFixDocDto> docs = new ArrayList<>();
        if (!w.description().isEmpty()) docs.add(new TaskFixDocDto(TaskFixDocDto.DESCRIPTION, "", null, w.description()));
        if (!w.requirements().isEmpty()) docs.add(new TaskFixDocDto(TaskFixDocDto.REQUIREMENTS, "", null, w.requirements()));
        if (q != null) for (var x : q.questions()) docs.add(new TaskFixDocDto(TaskFixDocDto.QUESTION_PREFIX + x.id(), "", null, List.of(x.content())));
        List<String> paths = new ArrayList<>();
        for (var d : w.documents()) {
            docs.add(new TaskFixDocDto(d.path(), "", DocKindService.guess(d.path().substring(d.path().lastIndexOf('/') + 1)), d.pages()));
            paths.add(d.path());
        }
        return new TaskFixTaskDto(code, "BIZ", docs, Map.of(), paths, List.of());
    }

    /** 고친 사본의 글을 글 단계 결과에 되돌려 쓴다(후속 질문은 에이전트가 보지 않는다) */
    static BizWritingDto applyWriting(BizWritingDto w, TaskFixTaskDto fixed) {
        Map<String, List<String>> pages = new LinkedHashMap<>();
        for (var d : fixed.docs()) pages.put(d.path(), d.pages());
        List<BizDraftDto.DocDraft> docs = w.documents().stream().map(d -> new BizDraftDto.DocDraft(d.path(), pages.getOrDefault(d.path(), d.pages()))).toList();
        return new BizWritingDto(pages.getOrDefault(TaskFixDocDto.DESCRIPTION, w.description()), pages.getOrDefault(TaskFixDocDto.REQUIREMENTS, w.requirements()), docs, w.taskFollowUp());
    }

    /** 고친 사본의 문항 문구를 문항 글 결과에 되돌려 쓴다(보기는 그대로) */
    static BizQuestionsDto applyQuestions(BizQuestionsDto q, TaskFixTaskDto fixed) {
        if (q == null) return null;
        Map<String, List<String>> pages = new LinkedHashMap<>();
        for (var d : fixed.docs()) pages.put(d.path(), d.pages());
        return new BizQuestionsDto(q.questions().stream().map(x -> {
            List<String> p = pages.get(TaskFixDocDto.QUESTION_PREFIX + x.id());
            return p == null || p.isEmpty() ? x : new BizQuestionsDto.Question(x.id(), p.getFirst(), x.choices());
        }).toList());
    }

    /** 에이전트 한 번의 결과: fixed 는 모두 고쳤을 때만 있다(없으면 다시 쓰기로 넘긴다) */
    public record Attempt(TaskFixTaskDto fixed, double costUsd, Map<String, Object> record) {}

    /**
     * 고칠 수 있는 지적만 있으면 에이전트를 돌린다. 안 돌렸으면 null(못 고치는 지적이 있거나, 남은 비용이 모자람).
     * budgetUsd: 이 과제의 남은 생성 비용. 에이전트의 총 비용 상한은 이 값과 설정 중 작은 쪽이다
     */
    public Attempt attempt(TaskFixTaskDto task, List<GenCheckResultDto> failed, double budgetUsd) {
        if (!fixable(failed) || budgetUsd < MIN_BUDGET_USD) return null;
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("findings", failed.stream().map(GenCheckResultDto::name).toList());
        try {
            TaskFixRunDto run = agent.runWithCopy(task, findings(failed), new TaskFixOptionsDto(null, null, null, null, Math.min(budgetUsd, agentMaxCostUsd)));
            TaskFixResultDto r = run.result();
            boolean fixed = r.publishable();
            record.put("outcome", fixed ? "fixed" : "handedOver");
            record.put("verdict", r.verdict());
            record.put("reasons", r.reasons());
            record.put("costUsd", GenReportService.round4(r.costUsd()));
            return new Attempt(fixed ? run.task() : null, r.costUsd(), record);
        } catch (RuntimeException e) {
            log.warn("생성 중 에이전트 수정 실패(다시 쓰기로 넘긴다): {}", e.toString());
            record.put("outcome", "handedOver");
            record.put("reasons", List.of("에이전트 실행 실패: " + e.getMessage()));
            record.put("costUsd", 0.0);
            return new Attempt(null, 0, record);
        }
    }
}
