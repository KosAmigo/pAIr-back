package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixOptionsDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixRunDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 마지막 실패 직전 마무리 수정: 생성이 끝났는데 코드 검사 실패가 남아 "검사 실패"로 저장될 비개발 과제에서, 남은 fail 이 모두 고칠 수 있는 코드 검사일 때만
 * 과제 수정 에이전트(TaskFixAgentService)를 한 번 불러 글을 사본에서 고친다. 기존 다시 만들기 흐름은 건드리지 않는다.
 * 스위치: pair.taskgen.final-fix.biz = on(기본) 또는 off. 고칠 수 있는 검사 목록: pair.taskgen.final-fix.checks(세미콜론으로 구분, 검사 이름에 쉼표가 있어서. 비우면 기본 목록).
 * 고친 글은 호출한 쪽이 코드 검사를 다시 돌려 모두 통과하고 사실(숫자, 날짜, 이름, 소제목)이 그대로일 때만 쓴다. 아니면 원래 실패본을 저장한다.
 * 코드 검사를 통과한 고친 글에는 답 노출 게이트 하나만 다시 돌려(TaskGeneratorService.leakAfterFix) 걸리거나 못 돌리면 원래 실패본을 저장한다.
 * 나머지 AI 검사(다른 품질 게이트, AI 단독 풀이)는 다시 돌리지 않고 경고 검사로 알린다
 */
@Service
@Slf4j
public class GenFixService {

    public static final String MODE_ON = "on";
    /** 관련 적은 문서의 검사 이름 꼬리표(BizPipelineService.FILLER_SUFFIX) */
    private static final String FILLER_SUFFIX = BizPipelineService.FILLER_SUFFIX;
    /** 기본 목록: 글만 다시 써서 고칠 수 있는 코드 검사(문서 구조, 문장 시작 반복, 같은 문장, 사건 없는 나열). 자료 분량과 숫자 밀도는 새 사실이 필요해 뺐다 */
    static final List<String> DEFAULT_CHECKS = List.of(BizCheckService.SHAPE_LAYOUT, BizCheckService.SHAPE_STYLE, TaskPipelineService.DUPLICATE_CHECK,
            TaskWritingService.CIRCULAR_CHECK);
    private static final Pattern TITLED_NAME = Pattern.compile("[가-힣]{2,4}\\s?(?:대표|이사|부장|차장|과장|팀장|대리|주임|사원|매니저|님)");

    private final TaskFixAgentService agent;
    private final boolean finalFix;
    private final Set<String> checks;

    public GenFixService(TaskFixAgentService agent, @Value("${pair.taskgen.final-fix.biz:on}") String finalFix,
            @Value("${pair.taskgen.final-fix.checks:}") String checks) {
        this.agent = agent;
        this.finalFix = MODE_ON.equalsIgnoreCase(finalFix == null ? "" : finalFix.strip());
        List<String> given = checks == null ? List.of() : java.util.Arrays.stream(checks.split(";")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        this.checks = new LinkedHashSet<>(given.isEmpty() ? DEFAULT_CHECKS : given);
    }

    /** 비개발 마무리 수정이 켜져 있는가 */
    public boolean finalFixOn() {
        return finalFix;
    }

    /** 남은 fail 이 모두 고칠 수 있는 코드 검사 목록 안에 있는가(비어 있으면 false) */
    boolean eligible(List<GenCheckResultDto> failed) {
        return !failed.isEmpty() && failed.stream().allMatch(c -> checks.contains(baseName(c.name())));
    }

    private static String baseName(String name) {
        return name.endsWith(FILLER_SUFFIX) ? name.substring(0, name.length() - FILLER_SUFFIX.length()) : name;
    }

    /** 실패한 검사를 에이전트가 읽는 지적으로 옮긴다: 날짜 검사는 DATE, 나머지는 글 다시 쓰기 */
    static List<TaskFixFindingDto> findings(List<GenCheckResultDto> failed) {
        List<TaskFixFindingDto> out = new ArrayList<>();
        for (GenCheckResultDto c : failed) {
            FixKindDto kind = BizDocDateGuardService.CHECK.equals(c.name()) ? FixKindDto.DATE : FixKindDto.REWRITE;
            String detail = c.detail() == null ? "" : c.detail();
            out.add(new TaskFixFindingDto(kind, "", c.name() + ": " + (detail.length() > 700 ? detail.substring(0, 700) : detail), Map.of()));
        }
        return out;
    }

    /** 저장 직전 글을 에이전트가 고치는 사본으로 옮긴다: 설명, 요구사항, 문서 쪽 글(관련 적은 문서 포함) */
    static TaskFixTaskDto toTask(String code, List<String> description, List<String> requirements, List<BizDraftDto.DocDraft> documents) {
        List<TaskFixDocDto> docs = new ArrayList<>();
        if (description != null && !description.isEmpty()) docs.add(new TaskFixDocDto(TaskFixDocDto.DESCRIPTION, "", null, description));
        if (requirements != null && !requirements.isEmpty()) docs.add(new TaskFixDocDto(TaskFixDocDto.REQUIREMENTS, "", null, requirements));
        List<String> paths = new ArrayList<>();
        for (var d : documents == null ? List.<BizDraftDto.DocDraft>of() : documents) {
            docs.add(new TaskFixDocDto(d.path(), "", DocKindService.guess(d.path().substring(d.path().lastIndexOf('/') + 1)), d.pages()));
            paths.add(d.path());
        }
        return new TaskFixTaskDto(code, "BIZ", docs, Map.of(), paths, List.of());
    }

    private static Map<String, List<String>> pagesByPath(TaskFixTaskDto task) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (var d : task.docs()) out.put(d.path(), d.pages());
        return out;
    }

    /** 고친 사본의 글을 글 단계 결과에 되돌려 쓴다(후속 질문은 그대로) */
    static BizWritingDto applyWriting(BizWritingDto w, TaskFixTaskDto fixed) {
        Map<String, List<String>> pages = pagesByPath(fixed);
        List<BizDraftDto.DocDraft> docs = w.documents().stream().map(d -> new BizDraftDto.DocDraft(d.path(), pages.getOrDefault(d.path(), d.pages()))).toList();
        return new BizWritingDto(pages.getOrDefault(TaskFixDocDto.DESCRIPTION, w.description()), pages.getOrDefault(TaskFixDocDto.REQUIREMENTS, w.requirements()), docs, w.taskFollowUp());
    }

    /** 고친 사본의 글을 관련 적은 자료 결과에 되돌려 쓴다: 바뀐 .pdf 만 다시 쓰고(머리 정보 줄은 코드가 다시 붙이므로 뗀다) 나머지는 그대로 */
    static FillerDto applyFiller(FillerDto f, TaskFixTaskDto fixed) {
        Map<String, List<String>> pages = pagesByPath(fixed);
        List<DevDraftDto.FileDraft> files = new ArrayList<>();
        for (var x : f.files()) {
            List<String> p = x.path().endsWith(".pdf") ? pages.get(x.path()) : null;
            if (p == null || p.isEmpty()) {
                files.add(x);
                continue;
            }
            files.add(new DevDraftDto.FileDraft(x.path(), String.join("\n\n", TaskFixGuardService.split(p).body())));
        }
        return new FillerDto(files);
    }

    private static String joined(TaskFixTaskDto t) {
        StringBuilder sb = new StringBuilder();
        for (var d : t.docs()) for (String p : d.pages()) sb.append(p).append('\n');
        return sb.toString();
    }

    private static Set<String> names(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = TITLED_NAME.matcher(text);
        while (m.find()) out.add(m.group().replaceAll("\\s", ""));
        return out;
    }

    private static Set<String> headingsOf(TaskFixTaskDto t) {
        Set<String> out = new LinkedHashSet<>();
        t.docs().forEach(d -> d.pages().forEach(p -> out.addAll(PdfMarkdownService.headings(p))));
        return out;
    }

    /** 고치기 전후의 사실 훼손(숫자, 날짜, 직함 붙은 이름, 소제목). 비어 있으면 훼손 없음. 글 전체를 합쳐서 비교한다 */
    static List<String> damage(TaskFixTaskDto before, TaskFixTaskDto after) {
        String b = joined(before), a = joined(after);
        List<String> out = new ArrayList<>();
        if (!BizNumbersService.numbers(b).equals(BizNumbersService.numbers(a))) out.add("숫자가 바뀜");
        if (!BizNumbersService.dates(b).equals(BizNumbersService.dates(a))) out.add("날짜가 바뀜");
        if (!names(b).equals(names(a))) out.add("이름이 바뀜");
        if (!headingsOf(before).equals(headingsOf(after))) out.add("소제목이 바뀜");
        return out;
    }

    /** 바뀐 글 분량: 글이 바뀐 문서마다 글자 수 차이의 절댓값 합 */
    static int changedChars(TaskFixTaskDto before, TaskFixTaskDto after) {
        Map<String, List<String>> was = pagesByPath(before);
        int sum = 0;
        for (var d : after.docs()) {
            List<String> p = was.get(d.path());
            if (p != null && !p.equals(d.pages())) sum += Math.abs(String.join("", d.pages()).length() - String.join("", p).length());
        }
        return sum;
    }

    /** 생성기 검사 이름을 에이전트 도구(run_checks)의 검사 이름으로 바꾼다. 구조와 문체만 이름이 다르다 */
    static Set<String> agentNames(Set<String> generatorChecks) {
        Set<String> out = new LinkedHashSet<>();
        for (String n : generatorChecks) {
            if (BizCheckService.SHAPE_LAYOUT.equals(n)) out.add(TaskFixCheckService.SHAPE_LAYOUT);
            else if (BizCheckService.SHAPE_STYLE.equals(n)) out.add(TaskFixCheckService.SHAPE_STYLE);
            else out.add(n);
        }
        return out;
    }

    /** 에이전트 한 번의 결과: fixed 는 에이전트가 모두 고쳤다고 했을 때만 있다 */
    public record Attempt(TaskFixTaskDto fixed, double costUsd, Map<String, Object> record) {}

    /** 에이전트를 한 번 돌린다(예산은 pair.task-fix.agent.*). 실패해도 예외 없이 고친 글 없는 결과를 돌려준다 */
    public Attempt attempt(TaskFixTaskDto task, List<GenCheckResultDto> failed) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("findings", failed.stream().map(GenCheckResultDto::name).toList());
        try {
            TaskFixRunDto run = agent.runWithCopy(task, findings(failed), TaskFixOptionsDto.defaults().withFocus(agentNames(checks)));
            TaskFixResultDto r = run.result();
            record.put("outcome", r.publishable() ? "fixed" : "handedOver");
            record.put("verdict", r.verdict());
            record.put("reasons", r.reasons());
            record.put("costUsd", GenReportService.round4(r.costUsd()));
            return new Attempt(r.publishable() ? run.task() : null, r.costUsd(), record);
        } catch (RuntimeException e) {
            log.warn("마무리 수정 에이전트 실패(원래 실패본을 저장한다): {}", e.toString());
            record.put("outcome", "handedOver");
            record.put("reasons", List.of("에이전트 실행 실패: " + e.getMessage()));
            record.put("costUsd", 0.0);
            return new Attempt(null, 0, record);
        }
    }
}
