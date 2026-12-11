package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 품질 게이트 평가(비용 발생): 정답 세트(gold-final.json)의 과제 폴더를 읽어 품질 게이트(답 노출 두 눈, 정답 키, 테스트 근거, 일관성)만 돌리고, 정답과 맞춰 놓침·오탐·적중률을 build/gate-eval/result.md 에 쓴다.
 * 과제를 새로 만들지 않는다.
 */
@SpringBootTest
@ActiveProfiles("examtest")
@EnabledIfEnvironmentVariable(named = "PAIR_TASKGEN_LIVE", matches = "1")
@Tag("slow")
class GateEvalLiveTest {

    static final Path OUT = Path.of("build", "gate-eval").toAbsolutePath();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired TaskGenAiService ai;
    @Autowired TaskGenProperties props;
    @Autowired TaskGenSolverService solver;

    /** 정답 키의 결정적 검사: 단답형 검산(CALC)과 다른 모델 풀이(SOLVE). 실패한 검사마다 위반 하나 */
    private List<Violation> deterministicKey(GateEvalSupport.Loaded l) {
        List<Violation> out = new ArrayList<>();
        for (var c : BizCheckService.forDraft(new PdfService(), solver, props.solverModel(), l.biz(), l.minutes())) {
            if (!c.name().equals(BizCheckService.CALC) && !c.name().equals(BizCheckService.SOLVE)) continue;
            var r = c.run(l.biz());
            if (r.detail() != null && r.detail().startsWith("형식이 맞지 않아")) continue;
            if (!r.ok() && r.needsRegeneration()) out.add(new Violation("M2", r.detail(), c.name(), ""));
        }
        return out;
    }

    @Autowired ConsistencyAgentService consistencyAgent;
    @Autowired ConsistencyPairService consistencyPairs;
    @Autowired com.pair.domain.agent.repository.AgentStepRepository agentSteps;

    private record Item(String id, String group, GateEvalSupport.GoldTask gold, GateEvalSupport.Loaded loaded, PlantedContradictionSupport.Spot spot) {}

    private static String env(String name, String def) {
        return System.getenv().getOrDefault(name, def);
    }

    /**
     * 일관성 검수 평가(비용 발생): 원래 일관성 위반 과제, 깨끗한 과제, 깨끗한 과제를 코드로 한 곳 바꾼 사본에 classic 과 에이전트를 같은 입력으로 돌려 한 표로 낸다.
     * PAIR_EVAL_TRACK(BIZ|DEV, 기본 BIZ), PAIR_EVAL_PLANTED(심을 사본 수, 기본 7), PAIR_EVAL_LABEL(결과 이름), PAIR_EVAL_METHODS(classic,agent),
     * PAIR_EVAL_MAX_USD(이 실행의 합계 상한, 기본 3: 넘으면 남은 과제는 돌리지 않는다). 결과는 build/gate-eval/consistency-라벨.md
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "PAIR_CONSISTENCY_EVAL", matches = "1")
    void evaluateConsistency() throws Exception {
        Path goldDir = Path.of(env("PAIR_GOLD_DIR", "../../taskgen-runs/_verify/gold")).toAbsolutePath().normalize();
        String track = env("PAIR_EVAL_TRACK", "BIZ");
        int plantedCount = Integer.parseInt(env("PAIR_EVAL_PLANTED", "7"));
        double maxUsd = Double.parseDouble(env("PAIR_EVAL_MAX_USD", "3"));
        String label = env("PAIR_EVAL_LABEL", "run");
        List<String> methods = List.of(env("PAIR_EVAL_METHODS", "classic,agent").split(","));
        int parallel = Integer.parseInt(env("PAIR_TASKGEN_PARALLEL", "4"));
        Files.createDirectories(OUT);

        int violationLimit = Integer.parseInt(env("PAIR_EVAL_VIOLATIONS", "99"));
        int cleanLimit = Integer.parseInt(env("PAIR_EVAL_CLEAN", "99"));
        int variants = Integer.parseInt(env("PAIR_EVAL_VARIANTS", "2")); // 과제마다 심을 사본 수(1이면 과제당 하나)
        List<Item> items = new ArrayList<>();
        int planted = 0, violations = 0, cleans = 0;
        for (var t : GateEvalSupport.loadGold(goldDir.resolve("gold-final.json"))) {
            if (!t.track().equals(track)) continue;
            boolean violation = t.violations().stream().anyMatch(v -> v.gate().equals("CONSISTENCY"));
            if (!violation && !t.kind().equals("clean")) continue;
            if (violation ? violations++ >= violationLimit : cleans++ >= cleanLimit) continue; // 비용 상한에 맞춰 과제 수를 줄인다
            var loaded = GateEvalSupport.loadTask(t.path());
            String id = t.path().getParent().getFileName() + "/" + t.path().getFileName();
            items.add(new Item(id, violation ? "violation" : "clean", t, loaded, null));
            for (int variant = 0; !violation && variant < variants && planted < plantedCount; variant++) { // 값이 적은 과제가 많아 한 과제에서 두 곳까지 따로 심는다
                var p = PlantedContradictionSupport.plant(loaded, variant);
                if (p.isPresent()) {
                    planted++;
                    items.add(new Item(id + "+planted" + variant, "planted", t, p.get().loaded(), p.get().spot()));
                }
            }
        }

        List<ConsistencyEvalSupport.Run> runs = Collections.synchronizedList(new ArrayList<>());
        List<String> errors = Collections.synchronizedList(new ArrayList<>());
        double[] spent = {0};
        try (ExecutorService pool = Executors.newFixedThreadPool(parallel)) {
            List<Future<?>> futures = new ArrayList<>();
            for (var item : items) {
                futures.add(pool.submit(() -> {
                    for (String method : methods) {
                        synchronized (spent) {
                            if (spent[0] >= maxUsd) {
                                errors.add(item.id() + " " + method + ": 상한 $" + maxUsd + " 에 닿아 돌리지 않음");
                                continue;
                            }
                        }
                        try {
                            var run = evaluateOne(item, method);
                            synchronized (spent) {
                                spent[0] += run.usd();
                            }
                            runs.add(run);
                            System.out.println("[consistency-eval] " + method + " " + item.group() + " " + item.id() + " hits=" + run.hits() + "/" + run.gold() + " flags=" + run.flags() + " usd=" + run.usd());
                        } catch (Exception | Error e) {
                            errors.add(item.id() + " " + method + ": " + e);
                        }
                    }
                }));
            }
            for (Future<?> f : futures) f.get();
        }
        StringBuilder md = new StringBuilder(ConsistencyEvalSupport.markdown(new ArrayList<>(runs), label + ", " + track));
        if (!errors.isEmpty()) {
            md.append("\n## 실행하지 못한 것\n\n");
            errors.forEach(e -> md.append("- ").append(e).append('\n'));
        }
        Files.writeString(OUT.resolve("consistency-" + label + ".md"), md.toString(), StandardCharsets.UTF_8);
    }

    /**
     * 후보 포함률(모델 호출 없음, 비용 0): 심은 값이 후보 쌍에 들어오는지. in: 심은 값이 든 쌍이 있다, partner: 그 쌍의 반대쪽이 원래 값(숫자만 비교)이다.
     * PAIR_EVAL_TRACK, PAIR_EVAL_PLANTED(최대 사본 수, 기본 99), PAIR_EVAL_MIX 를 따른다
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "PAIR_CANDIDATE_RECALL", matches = "1")
    void candidateRecall() throws Exception {
        Path goldDir = Path.of(env("PAIR_GOLD_DIR", "../../taskgen-runs/_verify/gold")).toAbsolutePath().normalize();
        String track = env("PAIR_EVAL_TRACK", "BIZ");
        int max = Integer.parseInt(env("PAIR_EVAL_PLANTED", "99"));
        int[] limits = {50, 100, 200};
        int[] in = new int[limits.length], partner = new int[limits.length];
        int planted = 0;
        StringBuilder md = new StringBuilder("# 후보 포함률\n\n");
        for (var t : GateEvalSupport.loadGold(goldDir.resolve("gold-final.json"))) {
            if (!t.track().equals(track) || !t.kind().equals("clean") || planted >= max) continue;
            var p = PlantedContradictionSupport.plant(GateEvalSupport.loadTask(t.path()), 0);
            if (p.isEmpty()) continue;
            planted++;
            var spot = p.get().spot();
            String changed = spot.changed().replaceAll("\\D", ""), original = spot.original().replaceAll("\\D", "");
            var material = PlantedContradictionSupport.material(p.get().loaded());
            md.append("- ").append(t.path().getFileName()).append(" ").append(spot.original()).append(" -> ").append(spot.changed());
            for (int i = 0; i < limits.length; i++) {
                var pairs = ConsistencyCandidateService.pairs(material, limits[i], true);
                boolean hasIn = false, hasPartner = false;
                for (var pair : pairs) {
                    String a = pair.a().raw().replaceAll("\\D", ""), b = pair.b().raw().replaceAll("\\D", "");
                    if (a.equals(changed) || b.equals(changed)) {
                        hasIn = true;
                        if (a.equals(original) || b.equals(original)) {
                            hasPartner = true;
                            if (i == 0) md.append("\n    ").append(ConsistencyPairService.input(List.of(pair)).replace("\n", "\n    "));
                        }
                    }
                }
                if (hasIn) in[i]++;
                if (hasPartner) partner[i]++;
                md.append(" | ").append(limits[i]).append(": ").append(hasIn ? "in" : "-").append(hasPartner ? "+partner" : "");
            }
            md.append('\n');
        }
        md.append("\n심은 ").append(planted).append("개\n");
        for (int i = 0; i < limits.length; i++) md.append("- 후보 ").append(limits[i]).append("개: 심은 값 포함 ").append(in[i]).append(", 짝(원래 값)까지 ").append(partner[i]).append('\n');
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve("candidate-recall.md"), md.toString(), StandardCharsets.UTF_8);
        System.out.println(md);
    }

    private ConsistencyEvalSupport.Run evaluateOne(Item item, String method) {
        long started = System.currentTimeMillis();
        var l = item.loaded();
        boolean dev = l.dev() != null;
        List<Violation> flags;
        long in, out;
        double usd;
        boolean decided = true;
        String note = "";
        if (method.equals(ConsistencyEvalSupport.CLASSIC)) {
            StageCallService calls = new StageCallService(ai, props, dev);
            TaskGenRequest form = new TaskGenRequest(l.track(), "", "", "SELF", l.minutes());
            String input = dev ? TaskReviewService.devInput(TaskReviewService.Check.CONSISTENCY, form, l.bp(), l.dev()) : TaskReviewService.bizInput(TaskReviewService.Check.CONSISTENCY, form, l.bp(), l.biz());
            flags = TaskReviewService.withoutFlawEvidence(new TaskReviewService(calls).run(TaskReviewService.Check.CONSISTENCY, TaskPipelineService.Stage.REVIEW, input).violations(), l.bp()).stream().filter(Violation::mustFix).filter(v -> !v.isSpelling()).toList();
            in = calls.usage().stream().mapToLong(com.pair.domain.taskgen.dto.StageUsageDto::inputTokens).sum();
            out = calls.usage().stream().mapToLong(com.pair.domain.taskgen.dto.StageUsageDto::outputTokens).sum();
            usd = calls.cost();
        } else {
            boolean pairsMethod = method.equals(ConsistencyEvalSupport.PAIRS);
            var r = pairsMethod ? consistencyPairs.run(dev, l.bp(), PlantedContradictionSupport.material(l)) : consistencyAgent.runAgent(dev, l.bp(), PlantedContradictionSupport.material(l));
            flags = r.violations();
            in = r.inputTokens();
            out = r.outputTokens();
            usd = StageCallService.cost(props, new com.pair.domain.taskgen.dto.StageUsageDto("AGENT", r.model(), r.effort(), in, out, 0));
            decided = r.decided();
            java.util.Map<String, Long> byTool = r.runId() == null ? java.util.Map.of() : agentSteps.findByRunIdOrderByIdAsc(r.runId()).stream().filter(s -> s.getToolName() != null)
                    .collect(java.util.stream.Collectors.groupingBy(com.pair.domain.agent.entity.AgentStep::getToolName, java.util.TreeMap::new, java.util.stream.Collectors.counting()));
            note = "model " + r.model() + ", model calls " + r.steps() + ", tool calls " + r.toolCalls() + ", tools " + byTool + ", ms " + r.millis() + ", dropped " + r.dropped() + (r.decided() ? "" : ", reason: " + r.reason());
        }
        if (method.equals(ConsistencyEvalSupport.CLASSIC)) note = "model " + props.stage(dev, "REVIEW").model() + ", ms " + (System.currentTimeMillis() - started);
        var gate = method.equals(ConsistencyEvalSupport.CLASSIC) ? GateEvalSupport.EvalGate.CONSISTENCY : GateEvalSupport.EvalGate.CONSISTENCY_AGENT;
        int gold, hits;
        List<String> notes = new ArrayList<>();
        if (!note.isEmpty()) notes.add(note);
        switch (item.group()) {
            case "violation" -> {
                var s = GateEvalSupport.score(item.gold(), gate, flags);
                gold = s.gold();
                hits = s.hits();
                s.misses().forEach(m -> notes.add("놓침: " + m.quote()));
            }
            case "planted" -> {
                gold = 1;
                hits = PlantedContradictionSupport.hit(item.spot(), flags) ? 1 : 0;
                notes.add("심은 곳: " + item.spot());
            }
            default -> {
                gold = 0;
                hits = 0;
            }
        }
        flags.forEach(f -> notes.add("지적 " + f.item() + " " + f.location() + ": " + f.quote().replaceAll("\\s+", " ") + " → " + f.fix()));
        return new ConsistencyEvalSupport.Run(item.id(), item.group(), method, gold, hits, flags.size(), in, out, usd, decided, notes);
    }

    @Test
    void evaluateGates() throws Exception {
        Path goldDir = Path.of(System.getenv().getOrDefault("PAIR_GOLD_DIR", "../../taskgen-runs/_verify/gold")).toAbsolutePath().normalize();
        int parallel = Integer.parseInt(System.getenv().getOrDefault("PAIR_TASKGEN_PARALLEL", "6"));
        String onlyTrack = env("PAIR_EVAL_TRACK", "");
        List<GateEvalSupport.GoldTask> tasks = GateEvalSupport.loadGold(goldDir.resolve("gold-final.json")).stream()
                .filter(t -> onlyTrack.isBlank() || t.track().equalsIgnoreCase(onlyTrack))
                .filter(t -> !"1".equals(env("PAIR_EVAL_NO_PLANTED", "")) || !t.kind().equals("planted")).toList();
        Files.createDirectories(OUT);
        String rawDirName = env("PAIR_EVAL_RAW_DIR", "");
        Path rawDir = rawDirName.isBlank() ? null : Path.of(rawDirName).toAbsolutePath();
        if (rawDir != null) Files.createDirectories(rawDir);

        List<GateEvalSupport.TaskScore> scores = Collections.synchronizedList(new ArrayList<>());
        List<String> errors = Collections.synchronizedList(new ArrayList<>());
        Map<String, double[]> totals = new java.util.concurrent.ConcurrentHashMap<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(parallel)) {
            List<Future<?>> futures = new ArrayList<>();
            for (var t : tasks) {
                futures.add(pool.submit(() -> {
                    try {
                        var loaded = GateEvalSupport.loadTask(t.path());
                        StageCallService calls = new StageCallService(ai, props, loaded.dev() != null);
                        TaskReviewService reviewer = new TaskReviewService(calls);
                        Map<GateEvalSupport.EvalGate, List<Violation>> flagged = GateEvalSupport.runGates(loaded, (check, stage, input) -> reviewer.run(check, stage, input).violations(), this::deterministicKey);
                        flagged.forEach((gate, flags) -> scores.add(GateEvalSupport.score(t, gate, flags)));
                        if (rawDir != null) {
                            flagged.forEach((gate, flags) -> {
                                try {
                                    Files.writeString(rawDir.resolve("raw-" + gate + ".txt"), t.kind() + " " + t.path() + "\n" + flags.stream().map(Object::toString).collect(java.util.stream.Collectors.joining("\n")) + "\n\n",
                                            StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                                } catch (java.io.IOException ex) {
                                    errors.add("raw: " + ex);
                                }
                            });
                        }
                        for (var u : calls.usage()) {
                            double[] sum = totals.computeIfAbsent(u.model(), k -> new double[4]);
                            synchronized (sum) {
                                sum[0] += u.inputTokens();
                                sum[1] += u.outputTokens();
                                sum[2] += StageCallService.cost(props, u);
                                sum[3]++;
                            }
                        }
                        System.out.println("[gate-eval] " + t.kind() + " " + t.path().getFileName() + " " + flagged.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().size()).toList());
                    } catch (Exception | Error e) {
                        errors.add(t.path() + ": " + e);
                    }
                }));
            }
            for (Future<?> f : futures) f.get();
        }
        StringBuilder md = new StringBuilder(GateEvalSupport.markdown(scores, tasks.size()));
        if (!errors.isEmpty()) {
            md.append("\n## 실행하지 못한 과제\n\n");
            errors.forEach(e -> md.append("- ").append(e).append('\n'));
        }
        md.append("\n## 모델별 호출과 비용 (과제 ").append(tasks.size()).append("개)\n\n| 모델 | 호출 | 입력 토큰 | 출력 토큰 | 비용($) |\n| --- | --- | --- | --- | --- |\n");
        totals.forEach((m, s) -> md.append(String.format("| %s | %.0f | %.0f | %.0f | %.4f |%n", m, s[3], s[0], s[1], s[2])));
        Files.writeString(OUT.resolve("result.md"), md.toString(), StandardCharsets.UTF_8);
    }
}
