package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.dto.TicketDto;
import com.pair.domain.taskgen.dto.BasisPickDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.BatchClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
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
 * 근거 고르기 오프라인 시험(비용 발생, 배치 호출). 폴더(PAIR_BASIS_DIR)의 통과한 출력 비교형 개발 과제마다 같은 테스트 근거 점검(BACKING)을 두 방식으로 돌린다.
 * A(지금 방식) = 설계도가 미리 정한 근거와 계획한 기대 결과. B(새 방식) = 사례 입력과 실제 기대 출력을 본 뒤 설계도 사실 목록에서 번호로 고른 근거와 실제 기대 출력.
 * OpenAI 배치는 한 번에 하나만 돌리므로 1차 배치(A 의 BACKING 과 B 의 근거 고르기)가 끝난 뒤 2차 배치(B 의 BACKING)를 보낸다.
 * 배치 id 는 PAIR_EVAL_RAW_DIR/batch-1.id, batch-2.id 에 남겨 다시 실행하면 이어서 기다린다(새로 보내지 않는다).
 * PAIR_BASIS_MODE: DRY(호출 없이 입력 크기만), AB(둘 다), A, B. 결과 줄은 basis-eval.jsonl 에 쓴다
 */
@SpringBootTest
@ActiveProfiles("examtest")
@EnabledIfEnvironmentVariable(named = "PAIR_TASKGEN_LIVE", matches = "1")
@Tag("slow")
class OutputBasisEvalLiveTest {

    private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final double TOKENS_PER_CHAR = 0.65;
    private static final long POLL_MS = 30_000;
    private static final long MAX_WAIT_MS = 6L * 3600_000;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired TaskGenProperties props;
    @Autowired BatchClient batch;

    /** 과제 하나의 시험 자료 */
    private record Prep(String name, Map<String, Object> row, TaskGenRequest form, DevDraftDto dev, BlueprintDto bp0, List<OutputCaseDto> hidden,
            Map<String, String> finalBasis, Map<String, String> plannedExpected, List<BlueprintDto.Fact> pool, String pickInput, String visible) {}

    private static String env(String name, String def) {
        return System.getenv().getOrDefault(name, def);
    }

    @Test
    void evaluateBasisPick() throws Exception {
        Path dir = Path.of(env("PAIR_BASIS_DIR", "")).toAbsolutePath().normalize();
        Path rawDir = Path.of(env("PAIR_EVAL_RAW_DIR", "build/basis-eval")).toAbsolutePath();
        String mode = env("PAIR_BASIS_MODE", "DRY");
        Set<String> only = env("PAIR_BASIS_ONLY", "").isBlank() ? Set.of() : Set.copyOf(Arrays.asList(env("PAIR_BASIS_ONLY", "").split(",")));
        Files.createDirectories(rawDir);
        List<Path> tasks;
        try (Stream<Path> s = Files.list(dir)) {
            tasks = s.filter(Files::isDirectory).filter(p -> Files.exists(p.resolve("blueprint.json"))).filter(p -> only.isEmpty() || only.contains(p.getFileName().toString())).sorted().toList();
        }
        Map<String, Prep> preps = new LinkedHashMap<>();
        for (Path t : tasks) {
            Prep p = prepare(t);
            preps.put(p.name(), p);
        }
        boolean a = mode.contains("A"), b = mode.contains("B");
        if ("DRY".equals(mode)) {
            for (var p : preps.values()) {
                p.row().put("pickInTok", (long) (p.pickInput().length() * TOKENS_PER_CHAR));
                p.row().put("backingInTok", (long) (backingInput(p, bpWith(p, p.finalBasis(), false)).length() * TOKENS_PER_CHAR));
                write(rawDir, "basis-eval-dry.jsonl", p.row());
            }
            System.out.println("[basis-eval] DRY 과제 " + preps.size() + "개");
            return;
        }

        TaskGenProperties.Stage review = props.stage(true, "REVIEW"), pick = props.stage(true, "CASES");
        double[] usd = new double[1];
        // 1차 배치: A 의 BACKING, B 의 근거 고르기
        List<BatchClient.Req> first = new ArrayList<>();
        for (var p : preps.values()) {
            if (a) first.add(reviewReq("A:" + p.name(), review, backingInput(p, bpWith(p, p.finalBasis(), false))));
            if (b) first.add(batch.generateReq("P:" + p.name(), pick.model(), OutputPromptService.BASIS, p.pickInput(), BasisPickDto.class, pick.maxTokens(), pick.effort()));
        }
        Map<String, BatchClient.Answer> got1 = runBatch(rawDir, "1", pick.model(), first);
        Map<String, Map<String, String>> picked = new HashMap<>();
        for (var p : preps.values()) {
            if (a) p.row().put("A", reviewRun(got1.get("A:" + p.name()), review.model(), usd));
            if (b) {
                BatchClient.Answer ans = got1.get("P:" + p.name());
                usd[0] += cost(pick, ans);
                if (ans == null || !ans.ok()) {
                    p.row().put("pickError", ans == null ? "결과 없음" : ans.error());
                    continue;
                }
                BasisPickDto bp = BatchClient.read(BasisPickDto.class, ans.text());
                Map<String, String> m = OutputBasisService.basisByCase(bp, p.pool());
                picked.put(p.name(), m);
                p.row().put("picked", m);
                p.row().put("pickedEmpty", p.hidden().stream().filter(c -> !m.containsKey(c.name())).map(OutputCaseDto::name).toList());
                p.row().put("pickEqualsFinal", p.hidden().stream().filter(c -> m.containsKey(c.name()) && m.get(c.name()).equals(p.finalBasis().get(c.name()))).count());
                p.row().put("bBasisNotInText", m.values().stream().filter(x -> !inText(p.visible(), x)).count());
                p.row().put("calc", bp.cases() == null ? List.of() : bp.cases().stream().map(BasisPickDto.Item::calc).toList());
            }
        }
        // 2차 배치: B 의 BACKING
        if (b) {
            List<BatchClient.Req> second = new ArrayList<>();
            for (var p : preps.values()) {
                Map<String, String> m = picked.get(p.name());
                if (m == null) continue;
                Map<String, String> bBasis = new HashMap<>();
                for (var c : p.hidden()) bBasis.put(c.name(), m.getOrDefault(c.name(), ""));
                second.add(reviewReq("B:" + p.name(), review, backingInput(p, bpWith(p, bBasis, true))));
            }
            Map<String, BatchClient.Answer> got2 = runBatch(rawDir, "2", review.model(), second);
            for (var p : preps.values()) if (picked.containsKey(p.name())) p.row().put("B", reviewRun(got2.get("B:" + p.name()), review.model(), usd));
        }
        for (var p : preps.values()) write(rawDir, "basis-eval.jsonl", p.row());
        System.out.println("[basis-eval] 과제 " + preps.size() + "개" + String.format(", 비용 $%.4f(배치 50%% 반영)", usd[0]));
    }

    private BatchClient.Req reviewReq(String id, TaskGenProperties.Stage cfg, String input) {
        return batch.generateReq(id, cfg.model(), TaskReviewService.systemFor(TaskReviewService.Check.BACKING, input), input, ReviewResultDto.class, cfg.maxTokens(), cfg.effort());
    }

    /** BACKING 답 하나를 읽어 필수 위반 수와 지적을 모은다 */
    private Map<String, Object> reviewRun(BatchClient.Answer ans, String model, double[] usd) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (ans == null || !ans.ok()) {
            m.put("error", ans == null ? "결과 없음" : ans.error());
            return m;
        }
        usd[0] += props.cost(model, new StageUsageDto("r", model, "", ans.inputTokens(), ans.outputTokens(), 0, "", StageUsageDto.BATCH, 0, "", ans.cachedInputTokens(), 0).tokens()) * 0.5;
        List<Violation> must = TaskReviewService.keep(TaskReviewService.Check.BACKING, false, BatchClient.read(ReviewResultDto.class, ans.text())).violations().stream().filter(Violation::mustFix).toList();
        m.put("must", must.size());
        m.put("mustRequired", must.stream().filter(v -> v.location() == null || !v.location().contains("optional_")).count());
        m.put("flags", must.stream().map(Violation::toString).toList());
        return m;
    }

    private double cost(TaskGenProperties.Stage cfg, BatchClient.Answer ans) {
        if (ans == null) return 0;
        return props.cost(cfg.model(), new StageUsageDto("p", cfg.model(), "", ans.inputTokens(), ans.outputTokens(), 0, "", StageUsageDto.BATCH, 0, "", ans.cachedInputTokens(), 0).tokens()) * 0.5;
    }

    /** 배치 하나를 보내고 끝날 때까지 기다린다. id 파일이 있으면 새로 보내지 않고 그 배치를 이어서 기다린다 */
    private Map<String, BatchClient.Answer> runBatch(Path rawDir, String phase, String model, List<BatchClient.Req> reqs) throws Exception {
        String vendor = BatchClient.vendorOf(model);
        Path idFile = rawDir.resolve("batch-" + phase + ".id");
        String id;
        if (Files.exists(idFile)) {
            id = Files.readString(idFile, StandardCharsets.UTF_8).strip();
            System.out.println("[basis-eval] 배치 " + phase + " 이어서 기다림 " + id);
        } else {
            id = batch.create(vendor, reqs);
            Files.writeString(idFile, id, StandardCharsets.UTF_8);
            System.out.println("[basis-eval] 배치 " + phase + " 보냄 " + id + " 요청 " + reqs.size() + "개");
        }
        long started = System.currentTimeMillis();
        BatchClient.Status st = batch.status(vendor, id);
        while (!st.done()) {
            if (System.currentTimeMillis() - started > MAX_WAIT_MS) throw new IllegalStateException("배치 " + id + " 가 " + MAX_WAIT_MS / 3600_000 + "시간 안에 안 끝남");
            Thread.sleep(POLL_MS);
            st = batch.status(vendor, id);
        }
        System.out.println("[basis-eval] 배치 " + phase + " 끝남: " + st.raw() + " " + st.finished() + "/" + st.total());
        return batch.answers(vendor, st);
    }

    private Prep prepare(Path t) throws Exception {
        var loaded = GateEvalSupport.loadTask(t);
        DevOutputBlueprintDto ob = JSON.readValue(Files.readString(t.resolve("blueprint.json"), StandardCharsets.UTF_8), DevOutputBlueprintDto.class);
        List<OutputCaseDto> cases = outputCases(t);
        List<OutputCaseDto> hidden = cases.stream().filter(c -> !c.sample()).toList();
        BlueprintDto bp0 = ob.toBlueprint();
        Map<String, String> byPlan = new HashMap<>();
        for (var c : cases) if (c.plan() != null) byPlan.put(c.plan(), c.name());
        Map<String, String> finalBasis = new HashMap<>();
        for (var c : hidden) finalBasis.put(c.name(), c.basis() == null ? "" : c.basis());
        Map<String, String> plannedExpected = new HashMap<>();
        for (var c : bp0.cases()) plannedExpected.put(byPlan.getOrDefault(c.name(), c.name()), c.expected());

        CommandListDto stub = ob.commandList() != null ? ob.commandList() : new CommandListDto("Main", null, null, null, null, null, null, List.of(), List.of());
        DevDraftDto dev = loaded.dev().withOutput(stub, cases, List.of(), List.of());
        JsonNode ticket = JSON.readTree(Files.readString(t.resolve("task.json"), StandardCharsets.UTF_8)).path("settings").path("ticket");
        if (!ticket.isMissingNode() && !ticket.isNull()) dev = dev.withTicket(JSON.treeToValue(ticket, TicketDto.class));
        String visible = visibleText(dev);

        // 사실 목록: 설계도의 업무 자료 사실 + 최종 근거 문장, 응시자가 보는 글에 그대로 있는 것만(M4)
        List<BlueprintDto.Fact> raw = new ArrayList<>(OutputBasisService.pool(bp0.facts()));
        for (var b : finalBasis.values()) if (!b.isBlank() && raw.stream().noneMatch(f -> f.text().equals(b))) raw.add(new BlueprintDto.Fact(b, "(자료)"));
        List<BlueprintDto.Fact> pool = raw.stream().filter(f -> inText(visible, f.text())).toList();

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("task", t.getFileName().toString());
        row.put("hidden", hidden.size());
        row.put("pool", pool.size());
        row.put("planMismatch", hidden.stream().filter(c -> !sameLines(plannedExpected.get(c.name()), c.expected())).count());
        row.put("aBasisInText", hidden.stream().filter(c -> inText(visible, finalBasis.get(c.name()))).count());
        String pickInput = OutputBasisService.input(stub, bp0.flaws(), pool, hidden);
        return new Prep(t.getFileName().toString(), row, new TaskGenRequest("DEV", "", "", "SELF", loaded.minutes()), dev, bp0, hidden, finalBasis, plannedExpected, pool, pickInput, visible);
    }

    private static String backingInput(Prep p, BlueprintDto bp) {
        return TaskReviewService.devInput(TaskReviewService.Check.BACKING, p.form(), bp, p.dev());
    }

    /** 숨은 사례의 근거(B 는 실제 기대 출력도)를 넣은 설계도. 사례 이름은 실제 이름(required_1)으로 맞춘다 */
    private static BlueprintDto bpWith(Prep p, Map<String, String> basis, boolean actualExpected) {
        BlueprintDto bp0 = p.bp0();
        List<BlueprintDto.Case> cs = new ArrayList<>();
        for (var c : p.hidden()) {
            String expected = actualExpected ? String.join(" / ", c.expected().strip().lines().map(String::strip).filter(l -> !l.isEmpty()).toList()) : p.plannedExpected().get(c.name());
            cs.add(new BlueprintDto.Case(c.name(), c.target(), expected == null ? "" : expected, basis.getOrDefault(c.name(), "")));
        }
        return new BlueprintDto(bp0.title(), bp0.summary(), bp0.code(), bp0.category(), bp0.competencies(), bp0.scenario(), bp0.api(), bp0.facts(), bp0.examples(),
                bp0.flaws(), bp0.judgments(), bp0.trapKeywords(), bp0.conclusion(), bp0.tables(), bp0.figures(), bp0.docs(), bp0.questionPlan(), cs, bp0.neededFiles(), bp0.fillers(),
                bp0.exampleSetups(), bp0.exampleNote());
    }

    private static String visibleText(DevDraftDto d) {
        StringBuilder sb = new StringBuilder(String.join("\n", d.description())).append('\n').append(String.join("\n", d.requirements()));
        d.files().forEach(f -> sb.append('\n').append(f.content()));
        return sb.toString();
    }

    private static boolean inText(String visible, String sentence) {
        if (sentence == null || sentence.isBlank()) return false;
        return visible.replaceAll("\\s+", "").contains(sentence.replaceAll("\\s+", ""));
    }

    private static boolean sameLines(String planned, String actual) {
        if (planned == null || actual == null) return false;
        List<String> a = Arrays.stream(planned.split(" / ")).map(String::strip).toList();
        List<String> b = actual.strip().lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
        return a.equals(b);
    }

    private static void write(Path rawDir, String file, Map<String, Object> row) throws Exception {
        synchronized (rawDir) {
            Files.writeString(rawDir.resolve(file), JSON.writeValueAsString(row) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }

    /** _gen/cases.json 의 사례 계획에 cases/이름.in, .out 파일의 입력과 기대 출력을 붙인다 */
    private static List<OutputCaseDto> outputCases(Path t) throws Exception {
        Path files = t.resolve("files");
        List<OutputCaseDto> plans = JSON.readValue(Files.readString(files.resolve("_gen/cases.json"), StandardCharsets.UTF_8),
                JSON.getTypeFactory().constructCollectionType(List.class, OutputCaseDto.class));
        List<OutputCaseDto> out = new ArrayList<>();
        for (var c : plans) {
            Path in = files.resolve("cases/" + c.name() + ".in"), exp = files.resolve("cases/" + c.name() + ".out");
            out.add(c.withInput(Files.exists(in) ? Files.readString(in, StandardCharsets.UTF_8) : "").withExpected(Files.exists(exp) ? Files.readString(exp, StandardCharsets.UTF_8) : ""));
        }
        return out;
    }
}
