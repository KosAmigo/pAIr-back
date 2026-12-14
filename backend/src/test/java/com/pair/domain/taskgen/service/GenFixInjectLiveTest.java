package com.pair.domain.taskgen.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.ModelClient;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.DoubleAdder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 마무리 수정 결함 주입 평가(돈이 든다). PAIR_FINALFIX_INJECT=prepare,run (쉼표로 단계 선택) 일 때만 돈다.
 * prepare: 운영 RDS 에서 공개된 비개발 과제를 읽기만 해 원본으로 고르고(DB 는 고치지 않는다), 마크다운 모양으로 되돌린 뒤 코드 검사를 전부 통과하는지 본다.
 * 통과한 원본의 문서 하나에 결함 하나(문서 구조, 같은 문장 중복, 문장 시작 반복, 사건 없는 나열)를 코드로 넣고, 그 검사 하나만 실패하는 사례만 남긴다.
 * run: 각 사례에 마무리 수정 에이전트를 한 번 돌리고 코드 검사를 다시 돌려 고쳤는지, 원본 대비 사실이 바뀌었는지 센다. agent_runs 는 DB 에 쓰지 않는다.
 * 산출물(과제 본문 사본 포함)은 PAIR_FINALFIX_OUT 폴더에만 둔다(커밋 안 함). 비용 한도: Anthropic 5달러 중 4.5달러에서 멈춤, OpenAI 는 부르지 않는다
 */
@SpringBootTest(properties = {"spring.main.lazy-initialization=true", "pair.scoring.recovery-enabled=false", "spring.flyway.enabled=false"})
@EnabledIfEnvironmentVariable(named = "PAIR_FINALFIX_INJECT", matches = ".+")
@Tag("slow")
class GenFixInjectLiveTest {

    static final Path DIR = Path.of(System.getenv().getOrDefault("PAIR_FINALFIX_OUT", "../../../pAIr-back/pilot-data/final-fix-eval")).toAbsolutePath().normalize();
    static final double COST_STOP = Double.parseDouble(System.getenv().getOrDefault("PAIR_FINALFIX_COST_STOP", "4.5"));
    static final int TASKS = 10;
    static final int PER_KIND = Integer.parseInt(System.getenv().getOrDefault("PAIR_FINALFIX_PER_KIND", "5"));

    enum Kind {
        STRUCTURE(BizCheckService.SHAPE_LAYOUT), DUPLICATE(TaskPipelineService.DUPLICATE_CHECK), STYLE(BizCheckService.SHAPE_STYLE), CIRCULAR(TaskWritingService.CIRCULAR_CHECK);

        final String check;

        Kind(String check) {
            this.check = check;
        }
    }

    record Case(String id, String code, Kind kind, String docPath, TaskFixTaskDto original, TaskFixTaskDto injected, String failDetail) {}

    record Row(String id, String code, Kind kind, String outcome, boolean fixed, List<String> damage, int changedChars, double costUsd, double agentCostUsd, long inTok, long outTok, long readTok,
            long writeTok, int steps, List<String> stillFailing, String verdict, List<String> reasons, boolean prodSaved, List<String> prodDamage) {}

    @MockitoBean JavaMailSender mail;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;
    @Autowired ModelClient client;
    @Autowired AgentDefinitionService defs;
    @Autowired TaskFixCheckService checks;
    @Autowired TaskFixRewriteService rewriter;
    @Autowired TaskGenProperties props;

    final ThreadLocal<long[]> tokens = ThreadLocal.withInitial(() -> new long[4]);

    @Test
    void evaluate() throws Exception {
        String stages = System.getenv("PAIR_FINALFIX_INJECT");
        Files.createDirectories(DIR);
        if (stages.contains("prepare")) prepare();
        if (stages.contains("run")) run();
    }

    // ---- 검사

    static String kindOf(String path) {
        return DocKindService.guess(path.substring(path.lastIndexOf('/') + 1));
    }

    /** 이번 평가가 보는 코드 검사 넷(구조, 문체, 중복, 순환) */
    List<GenCheckResultDto> core(TaskFixTaskDto t) {
        List<BizDraftDto.DocDraft> docs = GenFixFinalEvalLiveTest.pdfDocs(t);
        List<String> pages = docs.stream().flatMap(d -> d.pages().stream()).map(PdfMarkdownService::plain).toList();
        String brief = t.docs().stream().filter(TaskFixDocDto::pseudo).flatMap(d -> d.pages().stream()).reduce("", (x, y) -> x + "\n" + y);
        List<GenCheckResultDto> out = new ArrayList<>(BizCheckService.shapeChecks(docs, GenFixInjectLiveTest::kindOf));
        out.add(TaskWritingService.duplicateCheck(pages, brief, null));
        out.add(circular(t, docs));
        return out;
    }

    /** 사건 없는 나열 검사: 운영에서는 고쳐 쓴 뒤에도 남으면 실패가 아니라 경고로 바뀐다(BizPipelineService.styleWarning) */
    static GenCheckResultDto circular(TaskFixTaskDto t, List<BizDraftDto.DocDraft> docs) {
        GenCheckResultDto c = TaskWritingService.circularCheck(neededTexts(t, docs));
        return c.ok() ? c : new GenCheckResultDto(c.name(), false, c.detail(), GenCheckResultDto.WARN);
    }

    /** 사건 없는 나열 검사는 글 단계가 쓴 필요한 문서(문항 근거로 쓰인 문서)만 본다. 관련 적은 문서는 이 검사를 안 거친다 */
    static List<String> neededTexts(TaskFixTaskDto t, List<BizDraftDto.DocDraft> docs) {
        Set<String> needed = new LinkedHashSet<>();
        t.questionSources().values().forEach(needed::addAll);
        return docs.stream().filter(d -> needed.isEmpty() || needed.contains(d.path())).map(d -> BizRecordTableService.strippedPages(d.pages()).stream().map(PdfMarkdownService::plain).collect(java.util.stream.Collectors.joining("\n"))).toList();
    }

    /** 에이전트 도구가 자기 검사로 막는 실패(마무리 수정이 통과로 돌려보내기 전에 보는 것) */
    List<GenCheckResultDto> agentBlocking(TaskFixTaskDto t) {
        return checks.run(t, Set.of()).stream().filter(c -> !c.ok() && c.needsRegeneration()).toList();
    }

    /** 실패한 검사 이름들(핵심 넷은 수준 상관없이, 에이전트 쪽은 막는 것만) */
    Set<String> failing(TaskFixTaskDto t) {
        Set<String> out = new LinkedHashSet<>();
        core(t).stream().filter(c -> !c.ok()).forEach(c -> out.add(c.name()));
        agentBlocking(t).forEach(c -> out.add("에이전트:" + c.name()));
        return out;
    }

    /** 생성이 막는 실패만(fail 수준). 경고(문장 시작 반복, 표 줄 수 등)는 운영에서도 공개를 막지 않는다 */
    Set<String> blocking(TaskFixTaskDto t) {
        Set<String> out = new LinkedHashSet<>();
        core(t).stream().filter(GenCheckResultDto::needsRegeneration).forEach(c -> out.add(c.name()));
        return out; // 에이전트 도구 자체 검사(날짜, 모양 등)는 PDF 글에서 되살린 마크다운으로는 원본도 못 통과해서 기준에서 뺀다(요약에 따로 적는다)
    }

    /** 통과하지 못한 허용 목록 검사 이름(막는 것과 경고 모두) */
    Set<String> nonOk(TaskFixTaskDto t) {
        Set<String> out = new LinkedHashSet<>();
        core(t).stream().filter(c -> !c.ok()).forEach(c -> out.add(c.name()));
        return out;
    }

    /**
     * 결함 때문에 새로 생긴 문제 목록. 문체와 사건 없는 나열은 PDF 에서 되살린 원본도 이미 경고를 갖고 있어서, 검사 이름이 아니라 문제 항목(검사 내용)이 원본에 없던 것만 센다.
     * 구조와 중복은 원본이 통과하므로 실패하면 곧 새 문제다
     */
    List<String> newProblems(Kind kind, TaskFixTaskDto orig, TaskFixTaskDto cand) {
        Map<String, Integer> before = problemItems(kind, orig);
        List<String> out = new ArrayList<>();
        // 원본에 없던 문제이거나 원본보다 개수가 늘어난 문제만 새 문제다(원본이 이미 갖고 있던 경고를 줄이는 것은 새 문제가 아니다)
        problemItems(kind, cand).forEach((k, v) -> {
            if (v > before.getOrDefault(k, 0)) out.add(k + " " + v);
        });
        return out;
    }

    /** 문제 항목 → 개수. 문체는 (문서, 시작어) → 되풀이 수, 나열은 문서 번호 → 사건 없는 문장 수 */
    Map<String, Integer> problemItems(Kind kind, TaskFixTaskDto t) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (GenCheckResultDto c : core(t)) {
            if (!c.name().equals(kind.check) || c.ok()) continue;
            String d = c.detail() == null ? "" : c.detail();
            if (kind == Kind.CIRCULAR) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("문서 (\\d+): 문장 (\\d+)개 중 (\\d+)개").matcher(d);
                while (m.find()) out.put("문서 " + m.group(1), Integer.parseInt(m.group(3)));
            } else if (kind == Kind.STYLE) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:^| / )([^:/]+): \"([^\"]+)\"로 시작하는 문장이 (\\d+)개").matcher(d);
                while (m.find()) out.put(m.group(1) + " " + m.group(2), Integer.parseInt(m.group(3)));
            } else out.put(d, 1);
        }
        return out;
    }

    boolean coreOk(TaskFixTaskDto t, String check) {
        return core(t).stream().filter(c -> c.name().equals(check)).allMatch(GenCheckResultDto::ok);
    }

    // ---- 결함 넣기

    static TaskFixTaskDto replacePage(TaskFixTaskDto t, String path, int page, String text) {
        List<TaskFixDocDto> docs = new ArrayList<>();
        for (TaskFixDocDto d : t.docs()) {
            if (d.path().equals(path)) {
                List<String> pages = new ArrayList<>(d.pages());
                pages.set(page, text);
                docs.add(d.withPages(pages));
            } else docs.add(d);
        }
        return new TaskFixTaskDto(t.taskCode(), t.track(), docs, t.questionSources(), t.filePaths(), t.protectedTexts());
    }

    static final String INJECTED_HEADING = "## 추가 확인 사항";

    /** 결함으로 넣은 소제목은 사실 훼손 비교에서 뺀다(에이전트가 지우지 않고 아래에 있던 글을 옮겨 채운 경우도 같은 기준) */
    static TaskFixTaskDto withoutInjectedHeading(TaskFixTaskDto t) {
        List<TaskFixDocDto> docs = new ArrayList<>();
        for (TaskFixDocDto d : t.docs()) docs.add(d.withPages(d.pages().stream().map(p -> p.replace(INJECTED_HEADING + "\n", "").replace(INJECTED_HEADING, "")).toList()));
        return t.withDocs(docs);
    }

    static boolean isBody(String line) {
        String s = line.strip();
        return s.length() >= 60 && !s.startsWith("#") && !s.startsWith("|") && !PdfMarkdownService.META_KEYS.stream().anyMatch(k -> s.startsWith(k + ":"));
    }

    /** 결함을 넣은 사본. 못 넣으면 null */
    TaskFixTaskDto inject(Kind kind, TaskFixTaskDto t, TaskFixDocDto doc, TaskFixDocDto other) {
        for (int p = 0; p < doc.pages().size(); p++) {
            String[] lines = doc.pages().get(p).split("\\R", -1);
            switch (kind) {
                case STRUCTURE -> {
                    if (p != 0) continue;
                    int title = -1;
                    for (int i = 0; i < lines.length; i++) if (lines[i].startsWith("## ")) { title = i; break; }
                    List<String> out = new ArrayList<>(List.of(lines));
                    // 소제목 아래 본문이 없는 문서 구조 결함: 소제목 바로 앞에 본문 없는 소제목을 끼운다(소제목이 없는 문서는 맨 끝에 붙인다)
                    if (title >= 0) out.add(title, INJECTED_HEADING);
                    else out.add(INJECTED_HEADING);
                    return replacePage(t, doc.path(), p, String.join("\n", out));
                }
                case DUPLICATE -> {
                    if (other == null) return null;
                    String sentence = null;
                    for (String page : doc.pages()) {
                        for (String l : page.split("\\R")) {
                            if (!isBody(l)) continue;
                            for (String s : TaskWritingService.sentences(l)) if (s.length() >= 25 && s.length() <= 140) { sentence = s; break; }
                            if (sentence != null) break;
                        }
                        if (sentence != null) break;
                    }
                    if (sentence == null) return null;
                    for (int op = 0; op < other.pages().size(); op++) {
                        String[] ol = other.pages().get(op).split("\\R", -1);
                        for (int i = 0; i < ol.length; i++) {
                            if (!isBody(ol[i])) continue;
                            List<String> out = new ArrayList<>(List.of(ol));
                            out.add(i + 1, sentence);
                            return replacePage(t, other.path(), op, String.join("\n", out));
                        }
                    }
                    return null;
                }
                case STYLE -> {
                    // 본문 줄 5개의 첫 낱말을 같은 낱말로 맞춘다(문장 시작 반복)
                    List<Integer> body = new ArrayList<>();
                    for (int i = 0; i < lines.length; i++) {
                        String s = lines[i].strip();
                        if (s.length() >= 30 && !s.startsWith("#") && !s.startsWith("|") && !s.startsWith("**") && !PdfMarkdownService.META_KEYS.stream().anyMatch(k -> s.startsWith(k + ":"))) body.add(i);
                    }
                    if (body.size() < 5) continue;
                    String firstWord = lines[body.getFirst()].strip().replaceFirst("^-\\s+", "").split("\\s+")[0];
                    for (int k = 1; k < 5; k++) {
                        String s = lines[body.get(k)].strip();
                        String bullet = s.startsWith("- ") ? "- " : "";
                        String[] w = s.replaceFirst("^-\\s+", "").split("\\s+", 2);
                        if (w.length == 2) lines[body.get(k)] = bullet + firstWord + " " + w[1];
                    }
                    return replacePage(t, doc.path(), p, String.join("\n", lines));
                }
                case CIRCULAR -> {
                    String[] nouns = {"현황과 후속 조치", "대조 기준", "접수 방식", "처리 순서", "확인 범위", "담당 구분", "검토 방향", "보관 방법", "전달 경로", "정리 방식", "증빙 종류", "요청 유형", "판단 기준", "보고 형식"};
                    for (int i = 0; i < lines.length; i++) {
                        if (!isBody(lines[i])) continue;
                        for (int n = 3; n <= nouns.length; n++) {
                            StringBuilder sb = new StringBuilder(lines[i]);
                            for (int k = 0; k < n; k++) sb.append(' ').append(nouns[k]).append("을 안건으로 다뤘다.");
                            List<String> copy = new ArrayList<>(List.of(lines));
                            copy.set(i, sb.toString());
                            TaskFixTaskDto cand = replacePage(t, doc.path(), p, String.join("\n", copy));
                            if (!newProblems(Kind.CIRCULAR, t, cand).isEmpty()) return cand;
                        }
                        return null;
                    }
                }
            }
        }
        return null;
    }

    // ---- prepare

    void prepare() throws Exception {
        TaskFixSnapshotService snap = new TaskFixSnapshotService(db);
        List<Map<String, Object>> rows = db.queryForList("select code, category, time_limit_min from tasks where track = 'BIZ' and status = 'OPEN' and base_task_id is null "
                + "order by category, time_limit_min, created_at desc");
        Map<String, List<String>> buckets = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) buckets.computeIfAbsent(r.get("category") + "/" + r.get("time_limit_min"), k -> new ArrayList<>()).add((String) r.get("code"));
        System.out.println("[inject] 공개 비개발 과제 " + rows.size() + "개, 직무/시간 묶음 " + buckets.size() + "개: " + buckets.keySet());
        List<String> pickedCodes = new ArrayList<>();
        for (int round = 0; pickedCodes.size() < TASKS * 3 && round < 5; round++) {
            for (List<String> codes : buckets.values()) if (round < codes.size() && pickedCodes.size() < TASKS * 3) pickedCodes.add(codes.get(round));
        }
        // 원본 후보를 앞에서부터 보며 코드 검사를 전부 통과하는 것만 TASKS 개 고른다
        Map<String, TaskFixTaskDto> originals = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>(); // 이전 바퀴에서 쓴 원본(PAIR_FINALFIX_SKIP 폴더의 originals.json)은 건너뛴다
        String skipDir = System.getenv("PAIR_FINALFIX_SKIP");
        if (skipDir != null && !skipDir.isBlank()) seen.addAll(mapper.readValue(Files.readString(DIR.resolve(skipDir).resolve("originals.json")), new TypeReference<Map<String, Object>>() {}).keySet());
        for (String code : pickedCodes) {
            if (originals.size() >= TASKS) break;
            if (seen.contains(code)) continue;
            TaskFixTaskDto t = GenFixFinalEvalLiveTest.markdown(snap.build(code));
            if (GenFixFinalEvalLiveTest.pdfDocs(t).size() < 3) continue;
            List<GenCheckResultDto> coreBlock = core(t).stream().filter(GenCheckResultDto::needsRegeneration).toList();
            Set<String> bad = coreBlock.isEmpty() ? blocking(t) : new LinkedHashSet<>(coreBlock.stream().map(c -> c.name() + " => " + (c.detail() == null ? "" : c.detail().substring(0, Math.min(700, c.detail().length())))).toList());
            String warn = core(t).stream().filter(c -> !c.ok() && !c.needsRegeneration()).map(GenCheckResultDto::name).toList().toString();
            System.out.println("[inject] 원본 " + code + " 문서 " + GenFixFinalEvalLiveTest.pdfDocs(t).size() + "개, 막는 검사 " + (bad.isEmpty() ? "전부 통과" : "실패 " + bad) + ", 경고 " + warn);
            if (bad.isEmpty()) originals.put(code, t);
        }
        Files.writeString(DIR.resolve("originals.json"), pretty().writeValueAsString(originals), StandardCharsets.UTF_8);
        System.out.println("[inject] 통과한 원본 " + originals.size() + "개");

        EnumMap<Kind, Integer> count = new EnumMap<>(Kind.class);
        for (Kind k : Kind.values()) count.put(k, 0);
        List<Case> cases = new ArrayList<>();
        int ti = 0;
        for (var e : originals.entrySet()) {
            TaskFixTaskDto t = e.getValue();
            List<TaskFixDocDto> docs = t.docs().stream().filter(d -> !d.pseudo() && d.path().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")).toList();
            Set<Kind> usedHere = new LinkedHashSet<>();
            for (int slot = 0; slot < 2; slot++) {
                List<Kind> order = new ArrayList<>(List.of(Kind.values()));
                order.sort((a, b) -> Integer.compare(count.get(a), count.get(b)));
                for (Kind kind : order) {
                    if (count.get(kind) >= PER_KIND || usedHere.contains(kind)) continue;
                    // 에이전트 도구의 "모양(구조)"(머리 정보까지 봄)가 원본에서 이미 실패하는 과제는 구조 결함 평가에서 뺀다(되살린 마크다운의 한계)
                    if (kind == Kind.STRUCTURE && agentBlocking(t).stream().anyMatch(c -> c.name().equals(TaskFixCheckService.SHAPE_LAYOUT))) continue;
                    Case made = null;
                    for (int di = 0; di < docs.size() && made == null; di++) {
                        TaskFixDocDto doc = docs.get((di + ti) % docs.size());
                        TaskFixDocDto other = docs.get((di + ti + 1) % docs.size());
                        TaskFixTaskDto inj = inject(kind, t, doc, other);
                        if (inj == null) continue;
                        // 원본이 이미 경고로 갖고 있던 검사는 빼고, 결함을 넣어서 새로 실패한 검사가 목표 하나뿐이어야 한다
                        Set<String> before = nonOk(t);
                        Set<String> f = new LinkedHashSet<>(nonOk(inj));
                        f.removeAll(before); // 원본에 없던 실패 검사
                        boolean warnKind = kind == Kind.STYLE || kind == Kind.CIRCULAR;
                        Set<String> others = new LinkedHashSet<>(f);
                        others.remove(kind.check);
                        boolean only = others.isEmpty() && (warnKind ? !newProblems(kind, t, inj).isEmpty() : f.contains(kind.check));
                        if (warnKind) f = new LinkedHashSet<>(newProblems(kind, t, inj));
                        System.out.println("[inject]   " + e.getKey() + " " + kind + " " + doc.path() + " -> " + f + (only ? " 채택" : " 제외"));
                        if (only) {
                            String detail = core(inj).stream().filter(c -> c.name().equals(kind.check)).findFirst().map(GenCheckResultDto::detail).orElse("");
                            made = new Case(e.getKey() + "#" + kind, e.getKey(), kind, doc.path(), t, inj, detail);
                        }
                    }
                    if (made != null) {
                        cases.add(made);
                        count.merge(kind, 1, Integer::sum);
                        usedHere.add(kind);
                        break;
                    }
                }
            }
            ti++;
        }
        Files.writeString(DIR.resolve("cases.json"), pretty().writeValueAsString(cases), StandardCharsets.UTF_8);
        System.out.println("[inject] 사례 " + cases.size() + "개: " + count);
    }

    ObjectMapper pretty() {
        return mapper.copy().enable(SerializationFeature.INDENT_OUTPUT);
    }

    // ---- run

    void run() throws Exception {
        List<Case> cases = mapper.readValue(Files.readString(DIR.resolve("cases.json")), new TypeReference<>() {});
        AgentRunRepository runs = mock(AgentRunRepository.class);
        AgentStepRepository steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> i.getArgument(0));
        when(steps.save(any())).thenAnswer(i -> i.getArgument(0));
        ModelClient counting = mock(ModelClient.class, inv -> {
            try {
                Object r = inv.getMethod().invoke(client, inv.getArguments());
                if (r instanceof ModelClient.StepResult s) {
                    long[] a = tokens.get();
                    a[0] += s.inputTokens();
                    a[1] += s.outputTokens();
                    a[2] += s.cachedInputTokens();
                    a[3] += s.cacheWriteTokens();
                }
                return r;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        AgentRunnerService runner = new AgentRunnerService(defs, List.of(), counting, new AgentSchemaService(), runs, steps, mapper);
        TaskFixAgentService agent = new TaskFixAgentService(runner, defs, checks, rewriter, props, 40, 0.6, 6, 0.25);
        GenFixService fix = new GenFixService(agent, "on", "");
        DoubleAdder spent = new DoubleAdder();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Row>> futures = new ArrayList<>();
        for (Case c : cases) {
            futures.add(pool.submit(() -> {
                if (spent.sum() > COST_STOP) return new Row(c.id(), c.code(), c.kind(), "비용 한도로 건너뜀", false, List.of(), 0, 0, 0, 0, 0, 0, 0, 0, List.of(), "", List.of(), false, List.of());
                tokens.set(new long[4]);
                List<GenCheckResultDto> failed = List.of(new GenCheckResultDto(c.kind().check, false, c.failDetail(), "fail"));
                GenFixService.Attempt a = fix.attempt(c.injected(), failed);
                spent.add(a.costUsd());
                long[] tk = tokens.get();
                List<String> damage = List.of();
                int changed = 0;
                List<String> still = List.of();
                boolean ok = false;
                boolean prodSaved = false;
                List<String> prodDamage = List.of();
                if (a.fixed() != null) {
                    Files.writeString(DIR.resolve(c.id().replace('#', '-') + "-fixed.md"), GenFixFinalEvalLiveTest.dump(a.fixed()), StandardCharsets.UTF_8);
                    damage = GenFixService.damage(c.original(), c.kind() == Kind.STRUCTURE ? withoutInjectedHeading(a.fixed()) : a.fixed());
                    changed = GenFixService.changedChars(c.injected(), a.fixed());
                    still = new ArrayList<>(blocking(a.fixed()));
                    boolean warnKind = c.kind() == Kind.STYLE || c.kind() == Kind.CIRCULAR;
                    if (warnKind ? !newProblems(c.kind(), c.original(), a.fixed()).isEmpty() : !coreOk(a.fixed(), c.kind().check)) {
                        if (!still.contains(c.kind().check)) still.add(c.kind().check);
                    }
                    ok = still.isEmpty();
                    // 운영 기준: 운영 서비스는 (결함이 든) 고치기 전 글과 비교해 사실 훼손을 보고, 저장 직전에 fail 수준 검사만 다시 본다(문체와 나열은 경고라 막지 않는다)
                    prodDamage = GenFixService.damage(c.injected(), a.fixed());
                    prodSaved = prodDamage.isEmpty() && blocking(a.fixed()).isEmpty();
                }
                Object agentCost = a.record().get("agentCostUsd");
                return new Row(c.id(), c.code(), c.kind(), String.valueOf(a.record().get("outcome")), ok, damage, changed, a.costUsd(), agentCost instanceof Number n ? n.doubleValue() : 0, tk[0], tk[1], tk[2], tk[3],
                        0, still, String.valueOf(a.record().get("verdict")), a.record().get("reasons") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of(), prodSaved, prodDamage);
            }));
        }
        List<Row> rows = new ArrayList<>();
        for (Future<Row> f : futures) rows.add(f.get());
        pool.shutdown();
        for (Case c : cases) {
            String base = c.id().replace('#', '-');
            Files.writeString(DIR.resolve(base + "-original.md"), GenFixFinalEvalLiveTest.dump(c.original()), StandardCharsets.UTF_8);
            Files.writeString(DIR.resolve(base + "-injected.md"), GenFixFinalEvalLiveTest.dump(c.injected()), StandardCharsets.UTF_8);
        }
        Files.writeString(DIR.resolve("results.json"), pretty().writeValueAsString(rows), StandardCharsets.UTF_8);
        StringBuilder md = new StringBuilder("| 사례 | 유형 | 결과 | 재검사 | 사실 훼손 | 바뀐 글자 | 비용 | 입력 | 캐시 읽기 | 캐시 쓰기 | 출력 | 운영 기준 저장 | 운영 기준 훼손 |\n| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (Row r : rows) {
            md.append("| ").append(r.id()).append(" | ").append(r.kind()).append(" | ").append(r.outcome()).append(" | ").append(r.fixed() ? "전부 통과" : r.stillFailing().isEmpty() ? "-" : "남음 " + r.stillFailing())
                    .append(" | ").append(r.damage().isEmpty() ? "없음" : r.damage()).append(" | ").append(r.changedChars()).append(" | $").append(String.format("%.3f", r.costUsd())).append(" | ")
                    .append(r.inTok() - r.readTok() - r.writeTok()).append(" | ").append(r.readTok()).append(" | ").append(r.writeTok()).append(" | ").append(r.outTok()).append(" | ").append(r.prodSaved() ? "저장" : "원래 실패본").append(" | ").append(r.prodDamage().isEmpty() ? "없음" : r.prodDamage()).append(" |\n");
        }
        Files.writeString(DIR.resolve("summary.md"), md, StandardCharsets.UTF_8);
        System.out.println(md);
    }
}
