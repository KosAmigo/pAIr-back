package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * run_checks: 생성 중에만 돌던 자동 검사를 저장된 과제(또는 그 사본)에 돌린다(설계 AI_에이전트_도구 4절).
 * 검사 규칙은 생성기 함수(BizDocDateGuardService, BizCheckService, DocKindService)를 그대로 부른다. 복사하지 않는다.
 * 대상: 날짜, 모양, 분량, 형식, 요구사항 형식, 근거 표시. 유료 AI 검사(답 노출, 정답 키, 일관성)는 끼우는 자리만 있고 기본 꺼짐이다
 */
@Service
public class TaskFixCheckService {

    public static final String DATE = BizDocDateGuardService.CHECK;
    public static final String SHAPE_LAYOUT = "모양(구조)";
    public static final String SHAPE_STYLE = "모양(문체)";
    public static final String SIZE = "분량";
    public static final String FORMAT = "형식";
    public static final String REQUIREMENTS = "요구사항 형식";
    public static final String SOURCES = "근거 표시";
    public static final String TEXT = "글 깨짐";
    public static final String LEAK = "답 노출";
    public static final String ANSWER_KEY = "정답 키";
    public static final String CONSISTENCY = "일관성";
    /** 유료 AI 가 필요한 검사 이름 */
    public static final List<String> PAID_NAMES = List.of(LEAK, ANSWER_KEY, CONSISTENCY);

    private final List<TaskFixPaidCheckService> paidChecks;

    @Autowired
    public TaskFixCheckService(ObjectProvider<TaskFixPaidCheckService> paid) {
        this(paid.orderedStream().toList());
    }

    TaskFixCheckService(List<TaskFixPaidCheckService> paidChecks) {
        this.paidChecks = List.copyOf(paidChecks);
    }

    /** 모든 검사를 돌린다. paid 에 이름이 든 유료 검사만 켠다 */
    public List<GenCheckResultDto> run(TaskFixTaskDto task, Set<String> paid) {
        List<GenCheckResultDto> out = new ArrayList<>();
        out.add(dateCheck(task));
        out.addAll(shapeChecks(task));
        if ("BIZ".equals(task.track())) out.addAll(textChecks(task));
        out.add(sizeCheck(task));
        out.add(formatCheck(task));
        out.add(requirementsCheck(task));
        out.add(sourcesCheck(task));
        out.add(textCheck(task));
        for (String name : PAID_NAMES) out.add(paidResult(name, task, paid != null && paid.contains(name)));
        return out;
    }

    private GenCheckResultDto paidResult(String name, TaskFixTaskDto task, boolean enabled) {
        if (!enabled) return new GenCheckResultDto(name, true, "건너뜀: 유료 AI 검사가 꺼져 있습니다.", GenCheckResultDto.INFO);
        return paidChecks.stream().filter(c -> name.equals(c.name())).findFirst().map(c -> c.run(task))
                .orElseGet(() -> new GenCheckResultDto(name, false, "검사 구현이 없어 건너뜀", GenCheckResultDto.WARN));
    }

    private static GenCheckResultDto result(String name, List<String> fail, List<String> warn, String okText) {
        if (!fail.isEmpty()) return new GenCheckResultDto(name, false, String.join(" / ", fail));
        if (!warn.isEmpty()) return new GenCheckResultDto(name, false, String.join(" / ", warn), GenCheckResultDto.WARN);
        return new GenCheckResultDto(name, true, okText);
    }

    private static List<TaskFixDocDto> documents(TaskFixTaskDto task) {
        return task.docs().stream().filter(d -> !d.pseudo() && !d.pages().isEmpty()).toList();
    }

    private static String label(TaskFixDocDto d) {
        return BizCheckService.titleOf(d.path().contains(".") ? d.path() : d.path() + ".x") + (d.language().isEmpty() ? "" : "(" + d.language() + ")");
    }

    // ---- 검사 하나씩 ----

    private static GenCheckResultDto dateCheck(TaskFixTaskDto task) {
        List<String> bad = new ArrayList<>();
        for (var d : documents(task)) {
            if (d.kind() == null) continue;
            for (String p : BizDocDateGuardService.problems(d.pages(), null)) bad.add(label(d) + ": " + p);
        }
        return result(DATE, bad, List.of(), "문서의 날짜가 작성일과 맞습니다.");
    }

    private static List<GenCheckResultDto> shapeChecks(TaskFixTaskDto task) {
        List<String> fail = new ArrayList<>(), warn = new ArrayList<>();
        for (var d : documents(task)) {
            String layout = BizCheckService.layoutProblem(d.pages());
            if (layout != null) fail.add(label(d) + ": " + layout);
            if (d.kind() != null) {
                String frame = BizCheckService.frameProblem(d.kind(), d.pages());
                if (frame != null) fail.add(label(d) + ": " + frame);
                DocKindService.Kind kind = DocKindService.kinds().get(d.kind());
                String head = kind == null ? null : DocKindService.problem(kind, d.pages());
                if (head != null) fail.add(label(d) + ": " + head);
            }
            if (!DocShapeFixService.tidyBlanks(d.pages()).equals(d.pages())) fail.add(label(d) + ": 본문 없는 소제목이나 되풀이된 표 머리줄이 있습니다");
            String style = BizCheckService.startProblem(BizCheckService.openings(d.pages()));
            if (style != null) warn.add(label(d) + ": " + style);
        }
        return List.of(result(SHAPE_LAYOUT, fail, List.of(), "긴 문단, 소제목 틀, 머리 정보가 맞습니다."),
                result(SHAPE_STYLE, List.of(), warn, "문장 시작 반복이 없습니다."));
    }

    /**
     * 비개발 글 검사 둘(생성기와 같은 함수): 같은 문장이 자료에 한 번만 나옴, 사건 없이 항목만 나열하지 않음.
     * 나열 검사는 생성기에서도 고쳐 쓴 뒤에 남으면 경고라서 여기서도 경고로 낮춘다
     */
    private static List<GenCheckResultDto> textChecks(TaskFixTaskDto task) {
        List<TaskFixDocDto> docs = documents(task);
        List<String> pages = docs.stream().flatMap(d -> d.pages().stream()).map(PdfMarkdownService::plain).toList();
        String brief = task.docs().stream().filter(TaskFixDocDto::pseudo).flatMap(d -> d.pages().stream()).collect(java.util.stream.Collectors.joining("\n"));
        GenCheckResultDto circular = TaskWritingService.circularCheck(docs.stream()
                .map(d -> BizRecordTableService.strippedPages(d.pages()).stream().map(PdfMarkdownService::plain).collect(java.util.stream.Collectors.joining("\n"))).toList());
        return List.of(TaskWritingService.duplicateCheck(pages, brief, null),
                circular.ok() ? circular : new GenCheckResultDto(circular.name(), false, circular.detail(), GenCheckResultDto.WARN));
    }

    private static GenCheckResultDto sizeCheck(TaskFixTaskDto task) {
        List<String> fail = new ArrayList<>(), warn = new ArrayList<>();
        for (var d : documents(task)) {
            if (d.kind() == null) continue;
            String hard = BizCheckService.sizeProblem(d.kind(), d.pages(), BizCheckService.SIZE_TOLERANCE);
            if (hard != null) fail.add(label(d) + ": " + hard);
            else if (BizCheckService.sizeProblem(d.kind(), d.pages()) != null) warn.add(label(d) + ": " + BizCheckService.sizeProblem(d.kind(), d.pages()));
        }
        return result(SIZE, fail, warn, "분량과 표 줄 수가 종류별 상한 안입니다.");
    }

    private static GenCheckResultDto formatCheck(TaskFixTaskDto task) {
        List<String> bad = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (var d : task.docs()) {
            if (!seen.add(d.key())) bad.add("같은 글이 두 번 있습니다: " + d.key());
            if (d.pages().isEmpty() || d.pages().stream().anyMatch(GenTextService::blank)) bad.add("글이 비어 있습니다: " + d.key());
        }
        return result(FORMAT, bad, List.of(), "글마다 내용이 있고 겹치지 않습니다.");
    }

    private static final Pattern LEAD_NUMBER = Pattern.compile("^\\s*(\\d{1,2})\\.\\s*");
    /** 문장 끝이나 쉼표 뒤에 붙은 다음 번호("…밝힙니다. 4. 먼저 …") */
    private static final Pattern EMBEDDED_NUMBER = Pattern.compile("(?<=[.!?,다요])\\s+(?=\\d{1,2}\\.\\s)");

    /** 항목들을 줄과 붙은 번호로 나눈 조각 */
    static List<String> requirementPieces(List<String> items) {
        List<String> out = new ArrayList<>();
        for (String item : items) {
            for (String line : item.split("\\R")) {
                for (String piece : EMBEDDED_NUMBER.split(line)) if (!piece.isBlank()) out.add(piece.strip());
            }
        }
        return out;
    }

    /** 요구사항 형식 문제들: 빈 항목, 한 줄에 번호가 둘, 번호가 1부터 차례가 아님 */
    static List<String> requirementProblems(List<String> items) {
        List<String> bad = new ArrayList<>();
        if (items.stream().anyMatch(GenTextService::blank)) bad.add("빈 요구사항 항목이 있습니다");
        if (items.stream().anyMatch(i -> EMBEDDED_NUMBER.split(i.strip()).length > 1)) bad.add("한 줄에 번호가 둘 이상 붙어 있습니다");
        List<Integer> nums = new ArrayList<>();
        List<String> pieces = requirementPieces(items);
        for (String p : pieces) {
            var m = LEAD_NUMBER.matcher(p);
            if (m.find()) nums.add(Integer.parseInt(m.group(1)));
        }
        for (int i = 0; i < nums.size(); i++) {
            if (nums.get(i) != i + 1) {
                bad.add("요구사항 번호가 1부터 차례로 이어지지 않습니다(" + nums + ")");
                break;
            }
        }
        return bad;
    }

    /** 요구사항을 조각으로 나누고 번호가 있으면 1부터 다시 매긴다. 바뀐 것이 없으면 같은 목록 */
    static List<String> fixedRequirements(List<String> items) {
        List<String> pieces = requirementPieces(items);
        boolean numbered = pieces.stream().anyMatch(p -> LEAD_NUMBER.matcher(p).find());
        List<String> out = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            String body = LEAD_NUMBER.matcher(pieces.get(i)).replaceFirst("");
            out.add(numbered ? (i + 1) + ". " + body : body);
        }
        return out.equals(items) ? items : out;
    }

    private static GenCheckResultDto requirementsCheck(TaskFixTaskDto task) {
        List<String> bad = new ArrayList<>();
        for (var d : task.docs()) if (d.requirements()) requirementProblems(d.pages()).forEach(p -> bad.add(label(d) + ": " + p));
        return result(REQUIREMENTS, bad, List.of(), "요구사항 번호와 항목 모양이 맞습니다.");
    }

    /** 문항마다 근거 파일이 과제에 있고 서로 다른 2개 이상인가 */
    static List<String> sourceProblems(TaskFixTaskDto task) {
        List<String> bad = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : task.questionSources().entrySet()) {
            Set<String> distinct = new LinkedHashSet<>(e.getValue());
            for (String f : distinct) if (!task.filePaths().isEmpty() && !task.filePaths().contains(f)) bad.add("문항 " + e.getKey() + "의 근거 파일이 과제에 없습니다: " + f);
            if (distinct.size() < 2) bad.add("문항 " + e.getKey() + "의 근거 파일이 서로 다른 2개 이상이어야 합니다(" + distinct.size() + "개)");
        }
        return bad;
    }

    private static GenCheckResultDto sourcesCheck(TaskFixTaskDto task) {
        return result(SOURCES, sourceProblems(task), List.of(), "문항별 근거 파일 표시가 맞습니다.");
    }

    /** 글 깨짐(ID 앞 숫자, 자모, 반복, 입력 틀 라벨, 깨진 문자). 걸린 줄 원문이 상세에 들어간다 */
    private static GenCheckResultDto textCheck(TaskFixTaskDto task) {
        Map<String, String> parts = new java.util.LinkedHashMap<>();
        for (var d : task.docs()) if (!d.pages().isEmpty()) parts.put(d.key() + ":", String.join("\n", d.pages()));
        GenCheckResultDto r = TextIntegrityService.check(parts);
        return new GenCheckResultDto(TEXT, r.ok(), r.detail());
    }

    // ---- 지적 하나가 풀렸는지 ----

    /** 지적 종류별로 target 글에 남은 문제들(비어 있으면 풀림). 문서 종류를 몰라 검사를 못 하면 그 말을 돌려준다 */
    static List<String> remaining(FixKindDto kind, TaskFixTaskDto task, List<TaskFixDocDto> targets) {
        List<String> bad = new ArrayList<>();
        if (kind == FixKindDto.SOURCES) return sourceProblems(task);
        for (var d : targets) {
            switch (kind) {
                case DATE -> {
                    if (d.kind() == null) bad.add(label(d) + ": 문서 종류를 몰라 날짜를 검사할 수 없습니다");
                    else BizDocDateGuardService.problems(d.pages(), null).forEach(p -> bad.add(label(d) + ": " + p));
                }
                case TABLE_ROWS -> {
                    long rows = d.pages().stream().flatMap(p -> p.lines()).map(String::strip).filter(l -> l.startsWith("|") && !l.contains("---")).count();
                    if (rows > DocKindService.MAX_TABLE_ROWS) bad.add(label(d) + ": 표 줄이 " + rows + "개입니다");
                }
                case HEADING -> {
                    if (d.kind() == null) bad.add(label(d) + ": 문서 종류를 몰라 소제목을 검사할 수 없습니다");
                    else {
                        String frame = BizCheckService.frameProblem(d.kind(), d.pages());
                        DocKindService.Kind k = DocKindService.kinds().get(d.kind());
                        String head = k == null ? null : DocKindService.problem(k, d.pages());
                        if (frame != null) bad.add(label(d) + ": " + frame);
                        if (head != null) bad.add(label(d) + ": " + head);
                    }
                    if (!DocShapeFixService.tidyBlanks(d.pages()).equals(d.pages())) bad.add(label(d) + ": 본문 없는 소제목이 있습니다");
                }
                case LONG_PARAGRAPH -> {
                    String layout = BizCheckService.layoutProblem(d.pages());
                    if (layout != null) bad.add(label(d) + ": " + layout);
                }
                case REQUIREMENT_FORMAT -> requirementProblems(d.pages()).forEach(p -> bad.add(label(d) + ": " + p));
                default -> { }
            }
        }
        return bad;
    }
}
