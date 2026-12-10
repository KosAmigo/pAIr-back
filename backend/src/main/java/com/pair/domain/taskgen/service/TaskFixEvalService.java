package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.TaskFixCaseDto;
import com.pair.domain.taskgen.dto.TaskFixEvalResponse;
import com.pair.domain.taskgen.dto.TaskFixEvalResponse.CaseResult;
import com.pair.domain.taskgen.dto.TaskFixEvalSetDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixOptionsDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import com.pair.global.error.BadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

/**
 * 평가 세트(검토 노트의 지적을 옮겨 적은 JSON)를 한꺼번에 건식 실행한다. DB 에 쓰지 않는다.
 * 지적을 CODE, REWRITE, NONE 으로 나눈 개수는 과제 사본이 없어도 나온다. 판정은 과제 사본(snapshot-dir 의 {과제 코드}.json)이 있는 과제만 낸다
 */
@Service
public class TaskFixEvalService {

    public static final String DEFAULT_SET = "taskfix/eval-18.json";
    private static final Pattern SET_NAME = Pattern.compile("taskfix/[\\w.-]+\\.json");
    private static final Pattern CODE_NAME = Pattern.compile("[\\w.-]+");

    /** 실행 방식: 정해진 순서의 워크플로(기본), 에이전트 */
    public static final String MODE_WORKFLOW = "workflow";
    public static final String MODE_AGENT = "agent";

    private final TaskFixWorkflowService workflow;
    private final TaskFixAgentService agent;
    private final ObjectMapper mapper;
    private final String snapshotDir;
    private final String evalDir;

    public TaskFixEvalService(TaskFixWorkflowService workflow, TaskFixAgentService agent, ObjectMapper mapper, @Value("${pair.task-fix.snapshot-dir:}") String snapshotDir,
            @Value("${pair.task-fix.eval-dir:}") String evalDir) {
        this.workflow = workflow;
        this.agent = agent;
        this.mapper = mapper;
        this.snapshotDir = snapshotDir;
        this.evalDir = evalDir;
    }

    /** 평가 세트를 읽는다(taskfix/ 아래 .json 만). eval-dir 설정에 같은 파일 이름이 있으면 그것을, 없으면 클래스패스(테스트 자원)를 읽는다 */
    public TaskFixEvalSetDto load(String resource) {
        String name = resource == null || resource.isBlank() ? DEFAULT_SET : resource;
        if (!SET_NAME.matcher(name).matches()) throw new BadRequestException("평가 세트 이름이 맞지 않습니다: " + name);
        Path onDisk = evalDir == null || evalDir.isBlank() ? null : Path.of(evalDir, name.substring(name.lastIndexOf('/') + 1));
        try (InputStream in = onDisk != null && Files.isRegularFile(onDisk) ? Files.newInputStream(onDisk) : new ClassPathResource(name).getInputStream()) {
            return mapper.readValue(in, TaskFixEvalSetDto.class);
        } catch (IOException e) {
            throw new BadRequestException("평가 세트를 읽지 못했습니다: " + name);
        }
    }

    public TaskFixEvalResponse run(String resource, TaskFixOptionsDto options, String mode) {
        return run(load(resource), this::snapshot, options, mode);
    }

    /** 과제 하나를 mode 방식으로 고친다(건식). mode 가 agent 가 아니면 워크플로 */
    public TaskFixResultDto fix(TaskFixTaskDto task, List<TaskFixFindingDto> findings, TaskFixOptionsDto options, String mode) {
        return MODE_AGENT.equals(mode) ? agent.run(task, findings, options) : workflow.run(task, findings, options);
    }

    /** 과제 사본: snapshot-dir 의 {과제 코드}.json. 설정이 없거나 파일이 없으면 null */
    TaskFixTaskDto snapshot(String taskCode) {
        if (snapshotDir == null || snapshotDir.isBlank() || taskCode == null || !CODE_NAME.matcher(taskCode).matches()) return null;
        Path file = Path.of(snapshotDir, taskCode + ".json");
        if (!Files.isRegularFile(file)) return null;
        try {
            return mapper.readValue(file.toFile(), TaskFixTaskDto.class);
        } catch (IOException e) {
            return null;
        }
    }

    public TaskFixEvalResponse run(TaskFixEvalSetDto set, Function<String, TaskFixTaskDto> snapshots, TaskFixOptionsDto options, String mode) {
        List<TaskFixFindingDto> all = set.cases().stream().flatMap(c -> c.findings().stream()).toList();
        Map<String, Integer> ways = new LinkedHashMap<>();
        TaskFixWorkflowService.wayCounts(all).forEach((w, n) -> ways.put(w.name(), n));
        Map<String, Integer> verdicts = new LinkedHashMap<>();
        List<CaseResult> cases = new ArrayList<>();
        double cost = 0;
        for (TaskFixCaseDto c : set.cases()) {
            TaskFixTaskDto task = snapshots.apply(c.taskCode());
            if (task == null) {
                boolean refused = c.findings().stream().anyMatch(f -> f.kind().way() == FixKindDto.Way.NONE);
                cases.add(new CaseResult(c.id(), c.taskCode(), refused ? "과제 사본 없음. 못 고치는 지적이 있어 사본 없이도 공개 안 함" : "과제 사본 없음", null));
                if (refused) verdicts.merge(TaskFixResultDto.HIDE, 1, Integer::sum);
                continue;
            }
            TaskFixResultDto r = fix(task, c.findings(), options, mode);
            cost += r.costUsd();
            verdicts.merge(r.verdict(), 1, Integer::sum);
            cases.add(new CaseResult(c.id(), c.taskCode(), "", r));
        }
        return new TaskFixEvalResponse(set.set(), all.size(), ways, verdicts, cost, cases);
    }
}
