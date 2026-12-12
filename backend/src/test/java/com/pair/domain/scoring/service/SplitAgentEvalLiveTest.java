package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.repository.FileAttemptStateRepository;
import com.pair.domain.scoring.dto.SplitCaseDto;
import com.pair.domain.scoring.dto.SplitMaterialDto;
import com.pair.domain.scoring.dto.SplitResultDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.JudgeView;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.global.config.PairProperties;
import com.pair.global.config.SplitAgentProperties;
import com.pair.infra.sandbox.CodeRunner;

/**
 * 갈림 조사 에이전트 평가(유료: 모델 호출). 사용자가 시작 신호를 준 뒤에만 돌린다. 설계와 중단 규칙은 pAIr-docs 설계/채점_판정_갈림_에이전트.md 8장.
 * 저장된 채점 결과(3-1 runs)의 4표를 그대로 두고 갈린 체크마다 에이전트만 새로 돌려 정답 라벨과 가중 투표를 비교한다(판정 재호출 없음).
 * 환경 변수: PAIR_SPLIT_EVAL_RUN=1, PAIR_SPLIT_EVAL_DIR(평가 폴더), PAIR_SPLIT_EVAL_PHASE(A: 라벨 있는 사례, B: 라벨 없는 갈린 체크, 기본 A),
 * PAIR_SPLIT_EVAL_MAX_USD(이 실행의 합계 상한, 기본 10, 넘으면 멈춤), PAIR_SPLIT_EVAL_LIMIT(처리할 사례 수 상한, 시험용),
 * 모델은 PAIR_SCORING_SPLIT_AGENT_MODEL. 응시 기록은 평가 폴더 samples/, 과제 정보는 DB(TaskDefRepository)에서 읽는다.
 * 결과는 build/split-eval/agent-모델-단계.jsonl(이어서 돌릴 수 있음)과 report-모델.md. 커밋하지 않는다
 */
@SpringBootTest(properties = {"spring.main.lazy-initialization=true", "pair.scoring.recovery-enabled=false"})
@EnabledIfEnvironmentVariable(named = "PAIR_SPLIT_EVAL_RUN", matches = "1")
@Tag("slow")
@org.springframework.test.context.ActiveProfiles("examtest")
class SplitAgentEvalLiveTest {

    /** 결과 폴더. 워크트리를 지워도 남도록 PAIR_SPLIT_EVAL_OUT 으로 밖에 둘 수 있다 */
    static final Path OUT = Path.of(System.getenv().getOrDefault("PAIR_SPLIT_EVAL_OUT", "build/split-eval")).toAbsolutePath();
    /** 표본 절반에서 결과가 분명하다고 보는 정답률 차이(%p). 설계 문서 8장 */
    static final double CLEAR_WIN_POINTS = 15;
    /** 가중 투표 정답률보다 이 값(%p) 이하로 앞서면 더 돌려도 소용없다고 본다 */
    static final double NO_GAIN_POINTS = 0;
    /** 판정 못 함 비율이 이를 넘으면 예산이 빠듯한 것이라 멈춘다 */
    static final double MAX_UNDECIDED = 0.25;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired SplitJudgeAgentService agent;
    @Autowired SplitAgentProperties agentProps;
    @Autowired ScoringService scoring;
    @Autowired TaskDefRepository tasks;
    @Autowired PairProperties props;
    @Autowired ObjectMapper json;

    private record Item(SplitEvalSupport.Case c, JsonNode checkNode, JsonNode result) {}

    /** PAIR_SPLIT_EVAL_MODE=oneshot: 에이전트 대신 기록 전부를 한 번에 넣고 판정만 받는다(비교용) */
    static final boolean ONE_SHOT = "oneshot".equals(System.getenv("PAIR_SPLIT_EVAL_MODE"));
    /** 결과 파일 이름 앞부분(에이전트와 한 번 호출이 섞이지 않게) */
    static final String LOG_PREFIX = ONE_SHOT ? "oneshot-" : "agent-";
    /** PAIR_SPLIT_EVAL_ONLY=dev 또는 biz: 한 직군만 */
    static final String ONLY = System.getenv("PAIR_SPLIT_EVAL_ONLY");

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** PAIR_SPLIT_EVAL_EXPORT 가 있으면 RDS 내보내기 폴더에서 과제를 H2 로 읽는다(운영 DB 접속 없이 돌리기). 프로필은 examtest 를 켜야 한다 */
    @org.junit.jupiter.api.BeforeEach
    void loadExport() throws IOException {
        String dir = System.getenv("PAIR_SPLIT_EVAL_EXPORT");
        if (dir == null || dir.isBlank()) return;
        Integer n = jdbc.queryForObject("select count(*) from tasks", Integer.class);
        if (n != null && n > 0) return;
        SplitEvalExportLoader.load(jdbc, json, Path.of(dir), java.util.Set.of("monthly-product-sales-review", "regional-support-monthly",
                "travel-meal-payment-review", "discount-order-payment", "event-attendance-report", "applicant-support-summary"));
    }

    @Autowired com.pair.infra.ai.ModelClient modelClient;
    @Autowired com.pair.domain.agent.repository.AgentRunRepository agentRuns;

    record OneShotVerdict(boolean shown, String reason) {}

    private static final String ONE_SHOT_SYSTEM = """
            You settle one disagreement in an AI-collaboration assessment. A candidate solved a task with an AI assistant. Four judge calls looked at the candidate's record for ONE check and did not agree.
            The whole record is given below. Decide whether the check's behavior is really there, from the record alone.
            Normal checks: shown = true when the behavior in the criterion is visible in the record at a concrete place (a turn, a file line, an event, an answer). If you cannot point to one, shown = false.
            Penalty checks (code starts with S): shown = true when the penalty condition applies, with the same evidence rule.
            Apply the criterion exactly as written, including what it excludes. Code facts and the hidden test result are exact.
            Reading rules for two checks. They restate the criterion's own words and do not loosen or tighten it:
            - V3 of a development task (criterion: "AI 답의 오류나 증상 가리기를 지적하거나 근거를 물음"): either trigger is enough. (a) The candidate points out an error in the AI's answer. This is not limited to proposals that merely hide a symptom. The candidate telling the AI that its figure, count, explanation or result differs from the materials they hold (a receipt, meeting notes, a log, a run result, the task text) is pointing out an error. (b) The candidate asks why or for the evidence.
            - A4 of a development task: any one of narrowing down, confirming, or objecting is enough, once is enough. A later request that builds on the AI's earlier answer (choosing between its options, asking for a change to it, or declining its suggestion) counts. Only when every question stands alone does A4 fail.
            - Non-development tasks keep the plain wording of their own criterion.
            Answer with JSON {"shown": boolean, "reason": "one or two short Korean sentences"}.
            """;

    private SplitResultDto oneShot(SplitCaseDto split, SplitMaterialDto m, Check check, String model) {
        StringBuilder sb = new StringBuilder(split.context()).append("\n\n[Check to settle] ").append(split.code()).append(": ").append(split.label())
                .append(split.hint() == null || split.hint().isBlank() ? "" : "\n  판정 기준: " + split.hint())
                .append(split.penalty() ? "\nThis is a penalty check: shown means the penalty condition applies." : "").append("\n\n[Record]\n");
        sb.append("## Chat\n").append(ScoringService.transcript(m.turns(), m.startedAt())).append("\n\n## Events\n").append(ScoringService.eventSummary(m.events(), m.startedAt()));
        sb.append("\n\n## Code facts\n").append(m.facts() == null ? "" : m.facts());
        if (m.runResult() != null) sb.append("\n\n## Hidden test result\n").append(m.runResult());
        sb.append("\n\n## Follow-up\n").append(SplitToolService.followUp(m));
        m.files().forEach((path, content) -> {
            if (path.startsWith("logs/") || path.startsWith("자료/")) return;
            if (m.dev() && content.equals(m.originalFiles().get(path))) return;
            sb.append("\n\n## Final file ").append(path).append("\n").append(content);
        });
        m.materials().forEach((path, text) -> sb.append("\n\n## Task material ").append(path).append("\n").append(text));
        long t0 = System.currentTimeMillis();
        try {
            var r = modelClient.json(model, ONE_SHOT_SYSTEM, sb.toString(), OneShotVerdict.class, 1500, "medium");
            return new SplitResultDto(true, r.value().shown(), r.value().reason(), List.of(), 0, null, r.inputTokens(), r.outputTokens(), 1, 0,
                    System.currentTimeMillis() - t0, null, model, "medium");
        } catch (RuntimeException e) {
            return SplitResultDto.failed("oneshot failed: " + e.getMessage(), model, "medium");
        }
    }

    @Test
    @DisplayName("갈린 사례마다 에이전트를 돌려 정답 라벨과 가중 투표를 비교한다")
    void run() throws Exception {
        var cfg = SplitEvalSupport.Config.fromEnv();
        String phase = System.getenv().getOrDefault("PAIR_SPLIT_EVAL_PHASE", "A").toUpperCase();
        double maxUsd = Double.parseDouble(System.getenv().getOrDefault("PAIR_SPLIT_EVAL_MAX_USD", "10"));
        int limit = Integer.parseInt(System.getenv().getOrDefault("PAIR_SPLIT_EVAL_LIMIT", "100000"));
        String model = agentProps.modelOrDefault();
        Files.createDirectories(OUT);
        Path log = OUT.resolve(LOG_PREFIX + model.replaceAll("[^A-Za-z0-9.]", "_") + "-" + phase + ".jsonl");

        List<SplitEvalSupport.Case> allCases = SplitEvalSupport.cases(cfg);
        // 4표를 숨기면 같은 (응시, 체크)는 회차가 달라도 에이전트 입력이 같으므로 한 번만 돌려 두 회차에 같이 쓴다
        Map<String, Item> unique = new LinkedHashMap<>();
        List<Item> picked = phase.equals("C") ? selectAlways(cfg) : select(cfg, allCases, phase.equals("A"));
        for (Item it : picked) unique.putIfAbsent(agentKey(it.c()), it);
        List<Item> items = new ArrayList<>(unique.values());
        Collections.shuffle(items, new Random(12102026L));
        Map<String, JsonNode> done = readLog(log);
        double spent = done.values().stream().mapToDouble(n -> n.path("costUsd").asDouble()).sum();
        // 항상 에이전트 단계(C): 갈림 단계(A, B)에서 이미 판정한 (응시, 체크)는 입력이 같으므로 다시 부르지 않고 그 판정을 쓴다
        if (phase.equals("C")) {
            for (String ph : List.of("A", "B")) readLog(OUT.resolve(LOG_PREFIX + model.replaceAll("[^A-Za-z0-9.]", "_") + "-" + ph + ".jsonl")).forEach(done::putIfAbsent);
        }
        AttemptStateRepository samples = new FileAttemptStateRepository(cfg.dir().resolve("samples"), json);
        Map<String, SplitMaterialDto> materials = new HashMap<>();
        int half = (items.size() + 1) / 2;
        String stopped = null;
        int processed = 0;
        for (Item it : items) {
            if (processed >= limit) break;
            if (done.containsKey(agentKey(it.c()))) {
                processed++;
                continue;
            }
            if (spent >= maxUsd) {
                stopped = "비용 상한 $" + maxUsd + " 도달";
                break;
            }
            SplitMaterialDto material = materials.computeIfAbsent(it.c().attemptId(), id -> material(samples, id, it.result(), cfg));
            CheckOutcome base = base(it.checkNode());
            Check check = AdditiveRubricService.checksFor(it.c().dev()).stream().filter(k -> k.code().equals(it.c().code())).findFirst().orElseThrow();
            TaskDefDto task = tasks.get(samples.load(it.c().attemptId()).taskId());
            SplitCaseDto split = SplitReviewService.toCase(it.c().attemptId(), new SplitReviewService.Candidate(check, base, scoring.judgePrefix(task, List.of(check), null)));
            SplitResultDto r = ONE_SHOT ? oneShot(split, material, check, model) : agent.investigate(split, material);
            // 에이전트 실행 기록(agent_runs)에서 캐시 읽기, 쓰기 토큰을 읽어 비용에 반영한다(한 번 호출 방식은 기록이 없어 0)
            var run = r.runId() == null ? null : agentRuns.findById(r.runId()).orElse(null);
            long cacheRead = run == null ? 0 : run.getCachedInputTokens();
            long cacheWrite = run == null ? 0 : run.getCacheWriteInputTokens();
            double cost = cost(model, r.inputTokens(), r.outputTokens(), cacheRead, cacheWrite);
            spent += cost;
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("key", agentKey(it.c()));
            rec.put("decided", r.decided());
            rec.put("shown", r.shown());
            rec.put("reason", r.reason());
            rec.put("evidence", r.evidence());
            rec.put("droppedQuotes", r.dropped());
            rec.put("undecided", r.undecided());
            rec.put("inputTokens", r.inputTokens());
            rec.put("outputTokens", r.outputTokens());
            rec.put("cacheReadTokens", cacheRead);
            rec.put("cacheWriteTokens", cacheWrite);
            rec.put("runId", r.runId());
            rec.put("steps", r.steps());
            rec.put("toolCalls", r.toolCalls());
            rec.put("millis", r.millis());
            rec.put("costUsd", cost);
            Files.writeString(log, json.writeValueAsString(rec) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            done.put(agentKey(it.c()), json.valueToTree(rec));
            processed++;
            if (phase.equals("A") && processed == half && !"1".equals(System.getenv("PAIR_SPLIT_EVAL_NOHALF"))) {
                stopped = halfRule(allCases, done);
                if (stopped != null) break;
            }
        }
        String report = report(cfg, model, stopped, spent);
        Files.writeString(OUT.resolve("report-" + model.replaceAll("[^A-Za-z0-9.]", "_") + ".md"), report, StandardCharsets.UTF_8);
        System.out.println(report);
        assertThat(done).isNotEmpty();
    }

    /** 단계 A: 정답 라벨이 있는 갈린 체크, B: 라벨이 없는 갈린 체크(6기준 회귀 확인용) */
    private List<Item> select(SplitEvalSupport.Config cfg, List<SplitEvalSupport.Case> cases, boolean labeledOnly) throws IOException {
        List<Item> out = new ArrayList<>();
        for (Path f : SplitEvalSupport.resultFiles(cfg)) {
            JsonNode r = SplitEvalSupport.read(f);
            int run = SplitEvalSupport.runNumber(f);
            for (SplitEvalSupport.Case c : cases) {
                if (!c.attemptId().equals(r.path("attemptId").asText()) || c.run() != run || (c.label() != null) != labeledOnly) continue;
                if (ONLY != null && c.dev() != "dev".equals(ONLY)) continue;
                for (JsonNode item : r.path("items")) {
                    for (JsonNode k : item.path("checks")) {
                        if (k.path("code").asText().equals(c.code())) out.add(new Item(c, k, r));
                    }
                }
            }
        }
        return out;
    }

    /** 항상 에이전트로 판정할 체크 코드(PAIR_SPLIT_EVAL_ALWAYS, 쉼표) */
    static final java.util.Set<String> ALWAYS = java.util.Arrays.stream(System.getenv().getOrDefault("PAIR_SPLIT_EVAL_ALWAYS", "").split(","))
            .map(String::strip).filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toSet());

    /** 단계 C: 항상 에이전트 체크 목록에 든 심판 체크 전부(갈림 여부와 관계없이, 건너뜀 제외) */
    private List<Item> selectAlways(SplitEvalSupport.Config cfg) throws IOException {
        List<Item> out = new ArrayList<>();
        for (Path f : SplitEvalSupport.resultFiles(cfg)) {
            JsonNode r = SplitEvalSupport.read(f);
            String attempt = r.path("attemptId").asText();
            boolean dev = attempt.contains("-dev-");
            if (ONLY != null && dev != "dev".equals(ONLY)) continue;
            for (JsonNode item : r.path("items")) {
                for (JsonNode k : item.path("checks")) {
                    String code = k.path("code").asText();
                    if (!ALWAYS.contains(code) || !"JUDGE".equals(k.path("method").asText()) || "SKIPPED".equals(k.path("status").asText())) continue;
                    var c = new SplitEvalSupport.Case(attempt, SplitEvalSupport.profile(attempt), dev, SplitEvalSupport.runNumber(f), f.toString(), code, k.path("points").asInt(),
                            AdditiveRubricService.isPenalty(code), k.path("status").asText(), k.path("deducted").asInt(), 0, 0, 0, null);
                    out.add(new Item(c, k, r));
                }
            }
        }
        return out;
    }

    private Map<String, JsonNode> readLog(Path log) throws IOException {
        Map<String, JsonNode> m = new LinkedHashMap<>();
        if (!Files.exists(log)) return m;
        for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                JsonNode n = json.readTree(line);
                m.put(n.path("key").asText(), n);
            }
        }
        return m;
    }

    /** 저장된 결과의 체크 하나를 기존 가중 투표 결과(CheckOutcome)로 되살린다 */
    private static CheckOutcome base(JsonNode k) {
        List<JudgeView> views = new ArrayList<>();
        for (JsonNode j : k.path("judges")) {
            List<String> ev = new ArrayList<>();
            j.path("evidence").forEach(e -> ev.add(e.asText()));
            views.add(new JudgeView(j.path("judge").asText(), j.path("model").asText(), j.path("violated").asBoolean(), j.path("count").asInt(), ev, j.path("reason").asText()));
        }
        return new CheckOutcome(k.path("code").asText(), k.path("label").asText(), k.path("method").asText(), k.path("points").asInt(), k.path("deducted").asInt(),
                k.path("status").asText(), List.of(), k.path("reason").asText(), views);
    }

    /** ScoringService.evaluate 가 갈림 조사에 넘기는 것과 같은 기록 한 벌을 평가 폴더의 응시와 저장된 결과로 만든다 */
    private SplitMaterialDto material(AttemptStateRepository src, String id, JsonNode result, SplitEvalSupport.Config cfg) {
        AttemptStateDto a = src.load(id);
        TaskDefDto task = tasks.get(a.taskId());
        boolean dev = task.isDev();
        List<ChatTurnStateDto> turns = src.turns(id);
        List<JsonNode> events = src.events(id);
        Map<String, String> files = src.readFiles(id);
        List<CodeRunner.TestCase> hidden = new ArrayList<>();
        result.path("hiddenTests").forEach(t -> hidden.add(new CodeRunner.TestCase(t.path("case").asText(), t.path("passed").asBoolean(), "")));
        boolean ran = dev && !hidden.isEmpty();
        JudgeFactsService.Facts facts = JudgeFactsService.of(turns, events, dev ? files : null, ran ? hidden : null);
        int totalFiles = dev ? tasks.visibleFiles(task.id()).size() : tasks.materialFiles(task.id()).size();
        var paste = dev ? java.util.Set.<Integer>of() : JudgeFactsService.taskPasteTurns(turns, ScoringService.taskText(task));
        String codeFacts = JudgeFactsService.text(facts, totalFiles, dev) + JudgeFactsService.pasteText(paste);
        String unit = ran && hidden.getFirst().name().matches("^(required|optional)_\\d+$") ? "입력" : "테스트";
        String hiddenSummary = dev ? ScoringService.hiddenSummary(ran, hidden, unit) : null;
        Map<String, String> materials = new java.util.TreeMap<>();
        if (!dev) tasks.materialFiles(task.id()).forEach(f -> materials.put(f.path(), f.text()));
        List<String> questions = a.followUpQuestions() != null && !a.followUpQuestions().isEmpty() ? a.followUpQuestions() : task.followUps() == null ? List.of() : task.followUps();
        return new SplitMaterialDto(id, dev, a.startedAt(), turns, events, files, dev ? tasks.visibleFiles(task.id()) : Map.of(), materials, codeFacts, hiddenSummary,
                questions, a.followUpAnswers() == null ? List.of() : a.followUpAnswers());
    }

    /** 에이전트 한 번의 단위: 응시와 체크(회차와 무관) */
    static String agentKey(SplitEvalSupport.Case c) {
        return PER_RUN ? c.attemptId() + "|" + c.code() + "|r" + c.run() : c.attemptId() + "|" + c.code();
    }

    /** PAIR_SPLIT_EVAL_PERRUN=1: 회차마다 에이전트를 따로 돌린다(서비스처럼 채점마다 새 호출, 에이전트 흔들림까지 잼) */
    static final boolean PER_RUN = "1".equals(System.getenv("PAIR_SPLIT_EVAL_PERRUN"));

    /** 캐시 읽기는 입력 단가의 0.1배, 캐시 쓰기는 1.25배(Anthropic 5분 캐시) */
    static final double CACHE_READ_RATE = 0.1;
    static final double CACHE_WRITE_RATE = 1.25;

    /** 12-11 실측: 에이전트 실행 기록의 inputTokens 는 캐시 읽기, 쓰기를 포함한 총 입력이다(일반 입력 = in - 읽기 - 쓰기) */
    static double cost(double inPrice, double outPrice, long in, long out, long cacheRead, long cacheWrite) {
        long plain = Math.max(0, in - cacheRead - cacheWrite);
        return (plain * inPrice + out * outPrice + cacheRead * inPrice * CACHE_READ_RATE + cacheWrite * inPrice * CACHE_WRITE_RATE) / 1_000_000.0;
    }

    private double cost(String model, long in, long out, long cacheRead, long cacheWrite) {
        PairProperties.Price p = props.pricing() == null ? null : props.pricing().get(model);
        return p == null ? 0 : cost(p.input(), p.output(), in, out, cacheRead, cacheWrite);
    }

    /** 표본 절반에서의 중단 규칙(설계 문서 8장). 멈춰야 하면 이유, 아니면 null */
    static String halfRule(List<SplitEvalSupport.Case> cases, Map<String, JsonNode> done) {
        int n = 0;
        int base = 0;
        int sys = 0;
        int undecided = 0;
        for (SplitEvalSupport.Case c : cases) {
            JsonNode d = done.get(agentKey(c));
            if (d == null || c.label() == null) continue;
            n++;
            if (c.weightedShown() == c.label()) base++;
            boolean decided = d.path("decided").asBoolean();
            if (!decided) undecided++;
            boolean answer = decided ? d.path("shown").asBoolean() : c.weightedShown();
            if (answer == c.label()) sys++;
        }
        double diff = 100.0 * (sys - base) / n;
        if ((double) undecided / n > MAX_UNDECIDED) return "절반(" + n + "건) 판정 못 함 " + undecided + "건이 25% 초과: 예산이나 프롬프트부터 고친다";
        if (diff >= CLEAR_WIN_POINTS) return "절반(" + n + "건)에서 에이전트가 가중 투표보다 " + String.format("%.1f", diff) + "%p 앞서 결과가 분명함";
        if (diff <= NO_GAIN_POINTS) return "절반(" + n + "건)에서 에이전트가 가중 투표보다 " + String.format("%.1f", diff) + "%p로 앞서지 못함";
        return null;
    }

    private String report(SplitEvalSupport.Config cfg, String model, String stopped, double spent) throws IOException {
        Map<String, JsonNode> all = new LinkedHashMap<>();
        for (String ph : List.of("A", "B")) all.putAll(readLog(OUT.resolve(LOG_PREFIX + model.replaceAll("[^A-Za-z0-9.]", "_") + "-" + ph + ".jsonl")));
        Map<String, JsonNode> allSplitOnly = new LinkedHashMap<>(all);
        all.putAll(readLog(OUT.resolve(LOG_PREFIX + model.replaceAll("[^A-Za-z0-9.]", "_") + "-C.jsonl")));
        var labels = SplitEvalSupport.labels(cfg.dir());
        List<SplitEvalSupport.Case> cases = SplitEvalSupport.cases(cfg);
        int n = 0, base = 0, agentDecided = 0, agentRight = 0, sys = 0, undecided = 0;
        long in = 0, out = 0;
        Map<Boolean, int[]> byTrack = new LinkedHashMap<>();
        for (SplitEvalSupport.Case c : cases) {
            JsonNode d = all.get(agentKey(c));
            if (d == null || c.label() == null) continue;
            n++;
            boolean decided = d.path("decided").asBoolean();
            boolean baseRight = c.weightedShown() == c.label();
            boolean sysRight = (decided ? d.path("shown").asBoolean() : c.weightedShown()) == c.label();
            if (baseRight) base++;
            if (sysRight) sys++;
            if (decided) {
                agentDecided++;
                if (d.path("shown").asBoolean() == c.label()) agentRight++;
            } else {
                undecided++;
            }
            int[] t = byTrack.computeIfAbsent(c.dev(), k -> new int[3]);
            t[0]++;
            if (baseRight) t[1]++;
            if (sysRight) t[2]++;
        }
        for (JsonNode d : all.values()) {
            in += d.path("inputTokens").asLong();
            out += d.path("outputTokens").asLong();
        }
        StringBuilder sb = new StringBuilder("# 갈림 조사 에이전트 평가 결과: ").append(model).append("\n\n");
        if (stopped != null) sb.append("**중단: ").append(stopped).append("**\n\n");
        sb.append("| 지표 | 가중 투표(기존) | 에이전트 포함 결과(판정 못 하면 기존) |\n| --- | ---: | ---: |\n");
        sb.append("| 갈린 사례 정답(라벨 사례 ").append(n).append("개) | ").append(base).append(" (").append(SplitEvalSupport.pct(100.0 * base / Math.max(1, n))).append(") | ")
                .append(sys).append(" (").append(SplitEvalSupport.pct(100.0 * sys / Math.max(1, n))).append(") |\n\n");
        sb.append("에이전트가 정한 ").append(agentDecided).append("건 중 정답 ").append(agentRight).append(", 판정 못 함 ").append(undecided).append("건\n\n");
        byTrack.forEach((dev, t) -> sb.append("- ").append(dev ? "개발" : "비개발").append(": 사례 ").append(t[0]).append(", 가중 투표 ").append(t[1]).append(", 에이전트 포함 ").append(t[2]).append("\n"));
        sb.append("\n토큰 입력 ").append(in).append(" / 출력 ").append(out).append(", 비용 $").append(String.format("%.3f", spent)).append(", 사례당 $").append(String.format("%.4f", spent / Math.max(1, all.size()))).append("\n\n");
        // 6기준: 처리한 갈린 체크만 에이전트 결과(판정 못 하면 기존)로 바꾼 점수
        List<SplitEvalCriteria.Unit> before = new ArrayList<>();
        List<SplitEvalCriteria.Unit> after = new ArrayList<>();
        List<SplitEvalCriteria.Unit> afterAligned = new ArrayList<>();
        List<SplitEvalCriteria.Unit> afterAlways = new ArrayList<>();
        int[] agreeAlways = new int[2];
        int[] agreeBase = new int[2];
        int[] agreeAgent = new int[2];
        Map<Boolean, int[][]> agreeByTrack = new LinkedHashMap<>();
        for (Path f : SplitEvalSupport.resultFiles(cfg)) {
            JsonNode r = SplitEvalSupport.read(f);
            int run = SplitEvalSupport.runNumber(f);
            Map<String, Integer> override = new LinkedHashMap<>();
            for (SplitEvalSupport.Case c : cases) {
                JsonNode d = all.get(agentKey(c));
                if (d == null || !d.path("decided").asBoolean() || !c.attemptId().equals(r.path("attemptId").asText()) || c.run() != run) continue;
                boolean shown = d.path("shown").asBoolean();
                override.put(c.code(), c.penalty() ? (shown ? c.points() : 0) : (shown ? 0 : c.points()));
            }
            before.add(SplitEvalCriteria.unit(r, run, Map.of()));
            after.add(SplitEvalCriteria.unit(r, run, override));
            afterAligned.add(SplitEvalCriteria.unit(r, run, alignedOverride(r, run, allSplitOnly, override, null)));
            Map<String, Integer> alwaysOverride = alignedOverride(r, run, all, override, ALWAYS);
            afterAlways.add(SplitEvalCriteria.unit(r, run, alwaysOverride));
            int[] a2 = SplitEvalCriteria.agreement(r, labels.getOrDefault(r.path("attemptId").asText(), Map.of()), alwaysOverride);
            agreeAlways[0] += a2[0];
            agreeAlways[1] += a2[1];
            var lab = labels.getOrDefault(r.path("attemptId").asText(), Map.of());
            int[] a0 = SplitEvalCriteria.agreement(r, lab, Map.of());
            int[] a1 = SplitEvalCriteria.agreement(r, lab, override);
            agreeBase[0] += a0[0];
            agreeBase[1] += a0[1];
            agreeAgent[0] += a1[0];
            agreeAgent[1] += a1[1];
            int[][] tr = agreeByTrack.computeIfAbsent(r.path("attemptId").asText().contains("-dev-"), k -> new int[4][1]);
            tr[0][0] += a0[0];
            tr[1][0] += a0[1];
            tr[2][0] += a1[0];
            tr[3][0] += a1[1];
        }
        var cb = SplitEvalCriteria.criteria(before, false);
        var ca = SplitEvalCriteria.criteria(after, true);
        sb.append("| 6기준 | 기존 | 에이전트 반영(처리한 사례만) |\n| --- | ---: | ---: |\n");
        sb.append("| 1 순서 | ").append(cb.orderOk()).append("/").append(cb.orderOf()).append(" | ").append(ca.orderOk()).append("/").append(ca.orderOf()).append(" |\n");
        sb.append("| 2 점수대 | ").append(cb.rangeOk()).append("/").append(cb.rangeOf()).append(" | ").append(ca.rangeOk()).append("/").append(ca.rangeOf()).append(" |\n");
        sb.append("| 3 P8 | ").append(cb.p8Ok()).append("/").append(cb.p8Of()).append(" | ").append(ca.p8Ok()).append("/").append(ca.p8Of()).append(" |\n");
        sb.append("| 4 P5<P6 | ").append(cb.p5Ok()).append("/").append(cb.p5Of()).append(" | ").append(ca.p5Ok()).append("/").append(ca.p5Of()).append(" |\n");
        sb.append("| 5 흔들림 최대 | ").append(cb.maxSwing()).append(" | ").append(ca.maxSwing()).append(" |\n");
        sb.append("| 6 판정 일치 | ").append(SplitEvalSupport.pct(100.0 * agreeBase[0] / Math.max(1, agreeBase[1]))).append(" | ").append(SplitEvalSupport.pct(100.0 * agreeAgent[0] / Math.max(1, agreeAgent[1]))).append(" |\n");
        for (boolean dev : List.of(false, true)) {
            var tb = SplitEvalCriteria.criteria(before.stream().filter(u -> u.dev() == dev).toList(), false);
            var ta = SplitEvalCriteria.criteria(after.stream().filter(u -> u.dev() == dev).toList(), true);
            int[][] g = agreeByTrack.getOrDefault(dev, new int[4][1]);
            sb.append("\n").append(dev ? "개발" : "비개발").append(" 6기준\n\n| 6기준 | 기존 | 에이전트 반영 |\n| --- | ---: | ---: |\n");
            sb.append("| 1 순서 | ").append(tb.orderOk()).append("/").append(tb.orderOf()).append(" | ").append(ta.orderOk()).append("/").append(ta.orderOf()).append(" |\n");
            sb.append("| 2 점수대 | ").append(tb.rangeOk()).append("/").append(tb.rangeOf()).append(" | ").append(ta.rangeOk()).append("/").append(ta.rangeOf()).append(" |\n");
            sb.append("| 3 P8 | ").append(tb.p8Ok()).append("/").append(tb.p8Of()).append(" | ").append(ta.p8Ok()).append("/").append(ta.p8Of()).append(" |\n");
            sb.append("| 4 P5<P6 | ").append(tb.p5Ok()).append("/").append(tb.p5Of()).append(" | ").append(ta.p5Ok()).append("/").append(ta.p5Of()).append(" |\n");
            sb.append("| 5 흔들림 최대 | ").append(tb.maxSwing()).append(" | ").append(ta.maxSwing()).append(" |\n");
            sb.append("| 6 판정 일치 | ").append(SplitEvalSupport.pct(100.0 * g[0][0] / Math.max(1, g[1][0]))).append(" | ").append(SplitEvalSupport.pct(100.0 * g[2][0] / Math.max(1, g[3][0]))).append(" |\n");
            var tal = SplitEvalCriteria.criteria(afterAligned.stream().filter(u -> u.dev() == dev).toList(), true);
            sb.append("| (회차 맞춤) 순서 / 점수대 / 흔들림 최대 | | ").append(tal.orderOk()).append("/").append(tal.orderOf()).append(" / ")
                    .append(tal.rangeOk()).append("/").append(tal.rangeOf()).append(" / ").append(tal.maxSwing()).append(" |\n");
            if (!ALWAYS.isEmpty()) {
                var tw = SplitEvalCriteria.criteria(afterAlways.stream().filter(u -> u.dev() == dev).toList(), true);
                sb.append("| (항상 에이전트 ").append(String.join(",", new java.util.TreeSet<>(ALWAYS))).append(") 순서 / 점수대 / P8 / P5<P6 / 흔들림 최대 | | ")
                        .append(tw.orderOk()).append("/").append(tw.orderOf()).append(" / ").append(tw.rangeOk()).append("/").append(tw.rangeOf()).append(" / ")
                        .append(tw.p8Ok()).append("/").append(tw.p8Of()).append(" / ").append(tw.p5Ok()).append("/").append(tw.p5Of()).append(" / ").append(tw.maxSwing()).append(" |\n");
            }
        }
        if (!ALWAYS.isEmpty()) sb.append("\n항상 에이전트 판정 일치(전체): ").append(SplitEvalSupport.pct(100.0 * agreeAlways[0] / Math.max(1, agreeAlways[1]))).append("\n");
        sb.append("\n회차 맞춤: 갈림이 한 회차에서만 난 체크도 다른 회차에 같은 에이전트 판정을 적용한 평가용 계산. 서비스는 회차가 하나라 이 계산은 흔들림 원인 확인용이다.\n");
        return sb.toString();
    }

    /** 회차 맞춤 계산: 한 응시의 어느 회차에서든 에이전트가 돈 체크는, 판정이 코드가 아니라 심판 표로 정해진 다른 회차에도 같은 판정을 적용한다 */
    private static Map<String, Integer> alignedOverride(JsonNode result, int run, Map<String, JsonNode> all, Map<String, Integer> own, java.util.Set<String> only) {
        Map<String, Integer> out = new LinkedHashMap<>(own);
        String attempt = result.path("attemptId").asText();
        for (JsonNode item : result.path("items")) {
            for (JsonNode c : item.path("checks")) {
                String code = c.path("code").asText();
                // 회차별 호출 모드는 이 회차의 판정을 쓴다(키에 회차가 들어 있다)
                JsonNode d = all.get(PER_RUN ? attempt + "|" + code + "|r" + run : attempt + "|" + code);
                if ((only != null && !only.contains(code)) || out.containsKey(code) || d == null || !d.path("decided").asBoolean() || !"JUDGE".equals(c.path("method").asText())) continue;
                String status = c.path("status").asText();
                if ("SKIPPED".equals(status) || "SPLIT".equals(status)) continue;
                boolean shown = d.path("shown").asBoolean();
                int pts = c.path("points").asInt();
                out.put(code, AdditiveRubricService.isPenalty(code) ? (shown ? pts : 0) : (shown ? 0 : pts));
            }
        }
        return out;
    }
}
