package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.dto.TicketDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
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
 * 출력 비교형 개발 과제의 검수 품질 게이트 평가(비용 발생, 직접 호출). 폴더(PAIR_OUTPUT_EVAL_DIR)의 과제를 출력 비교형으로 읽어
 * 답 노출(LEAK), 테스트 근거(BACKING), 설계도 조기 점검(BLUEPRINT)을 돌리고 지적 원문을 PAIR_EVAL_RAW_DIR 에 쓴다.
 * 모든 과제를 깨끗하다고 가정하지 않는다: 점수는 매기지 않고 지적만 모은다. 품질 게이트는 PAIR_EVAL_GATES(LEAK,BACKING,BLUEPRINT)로 고른다.
 */
@SpringBootTest
@ActiveProfiles("examtest")
@EnabledIfEnvironmentVariable(named = "PAIR_TASKGEN_LIVE", matches = "1")
@Tag("slow")
class OutputGateEvalLiveTest {

    private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired TaskGenAiService ai;
    @Autowired TaskGenProperties props;

    private static String env(String name, String def) {
        return System.getenv().getOrDefault(name, def);
    }

    @Test
    void evaluateOutputGates() throws Exception {
        Path dir = Path.of(env("PAIR_OUTPUT_EVAL_DIR", "")).toAbsolutePath().normalize();
        Path rawDir = Path.of(env("PAIR_EVAL_RAW_DIR", "build/gate-eval-output")).toAbsolutePath();
        List<String> gates = List.of(env("PAIR_EVAL_GATES", "LEAK,BACKING,BLUEPRINT").split(","));
        double maxUsd = Double.parseDouble(env("PAIR_EVAL_MAX_USD", "1.5"));
        int parallel = Integer.parseInt(env("PAIR_TASKGEN_PARALLEL", "6"));
        Files.createDirectories(rawDir);
        List<Path> tasks;
        try (Stream<Path> s = Files.list(dir)) {
            tasks = s.filter(Files::isDirectory).filter(p -> Files.exists(p.resolve("blueprint.json"))).sorted().toList();
        }
        double[] spent = new double[1];
        List<String> errors = Collections.synchronizedList(new ArrayList<>());
        List<String> summary = Collections.synchronizedList(new ArrayList<>());
        try (ExecutorService pool = Executors.newFixedThreadPool(parallel)) {
            List<Future<?>> futures = new ArrayList<>();
            for (Path t : tasks) {
                futures.add(pool.submit(() -> {
                    synchronized (spent) {
                        if (spent[0] >= maxUsd) {
                            errors.add(t.getFileName() + ": 상한 초과로 건너뜀");
                            return;
                        }
                    }
                    try {
                        runTask(t, gates, rawDir, summary, spent);
                    } catch (Exception | Error e) {
                        errors.add(t.getFileName() + ": " + e);
                    }
                }));
            }
            for (Future<?> f : futures) f.get();
        }
        // 과제마다 비용을 더해 상한(PAIR_EVAL_MAX_USD)을 넘으면 남은 과제는 건너뛴다
        Files.writeString(rawDir.resolve("summary.txt"), String.join("\n", summary) + "\n\n오류:\n" + String.join("\n", errors) + "\n", StandardCharsets.UTF_8);
        System.out.println("[output-gate-eval] 과제 " + tasks.size() + "개, 오류 " + errors.size());
    }

    private void runTask(Path t, List<String> gates, Path rawDir, List<String> summary, double[] spent) throws Exception {
        var loaded = GateEvalSupport.loadTask(t);
        DevOutputBlueprintDto ob = JSON.readValue(Files.readString(t.resolve("blueprint.json"), StandardCharsets.UTF_8), DevOutputBlueprintDto.class);
        List<OutputCaseDto> cases = outputCases(t);
        // 설계도 사례 이름(required_영수증_1 꼴 계획 이름)을 실제 사례 이름(required_1)으로 바꾼다(운영도 만든 뒤 번호를 다시 붙인다)
        Map<String, String> byPlan = new java.util.HashMap<>();
        for (var c : cases) if (c.plan() != null) byPlan.put(c.plan(), c.name());
        BlueprintDto bp0 = ob.toBlueprint();
        List<BlueprintDto.Case> renamed = bp0.cases().stream().map(c -> new BlueprintDto.Case(byPlan.getOrDefault(c.name(), c.name()), c.situation(), c.expected(), c.basis())).toList();
        BlueprintDto bp = new BlueprintDto(bp0.title(), bp0.summary(), bp0.code(), bp0.category(), bp0.competencies(), bp0.scenario(), bp0.api(), bp0.facts(), bp0.examples(),
                bp0.flaws(), bp0.judgments(), bp0.trapKeywords(), bp0.conclusion(), bp0.tables(), bp0.figures(), bp0.docs(), bp0.questionPlan(), renamed, bp0.neededFiles(), bp0.fillers(),
                bp0.exampleSetups(), bp0.exampleNote());
        CommandListDto stub = ob.commandList() != null ? ob.commandList() : new CommandListDto("Main", null, null, null, null, null, null, List.of(), List.of());
        DevDraftDto dev = loaded.dev().withOutput(stub, cases, List.of(), List.of());
        JsonNode ticket = JSON.readTree(Files.readString(t.resolve("task.json"), StandardCharsets.UTF_8)).path("settings").path("ticket");
        if (!ticket.isMissingNode() && !ticket.isNull()) dev = dev.withTicket(JSON.treeToValue(ticket, TicketDto.class));

        StageCallService calls = new StageCallService(ai, props, true);
        TaskReviewService reviewer = new TaskReviewService(calls);
        TaskGenRequest form = new TaskGenRequest("DEV", "", "", "SELF", loaded.minutes());
        StringBuilder line = new StringBuilder(t.getFileName().toString());
        for (String g : gates) {
            List<String> flags = new ArrayList<>();
            switch (g) {
                case "LEAK" -> reviewer.run(TaskReviewService.Check.LEAK, Stage.REVIEW, TaskReviewService.devInput(TaskReviewService.Check.LEAK, form, bp, dev)).violations().stream().filter(Violation::mustFix).forEach(v -> flags.add(v.toString()));
                case "BACKING" -> reviewer.run(TaskReviewService.Check.BACKING, Stage.REVIEW, TaskReviewService.devInput(TaskReviewService.Check.BACKING, form, bp, dev)).violations().stream().filter(Violation::mustFix).forEach(v -> flags.add(v.toString()));
                case "BLUEPRINT" -> {
                    List<DevOutputBlueprintDto.CasePlan> samples = ob.cases().stream().filter(c -> c.name() != null && c.name().startsWith(OutputCaseDto.SAMPLE)).toList();
                    flags.addAll(reviewer.outputBlueprintProblems(bp, samples));
                }
                default -> throw new IllegalArgumentException(g);
            }
            line.append(' ').append(g).append('=').append(flags.size());
            synchronized (rawDir) {
                Files.writeString(rawDir.resolve("raw-" + g + ".txt"), "== " + t.getFileName() + " (" + flags.size() + ")\n" + String.join("\n", flags) + "\n\n",
                        StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            }
        }
        double usd = StageCallService.cost(props, calls.usage());
        synchronized (spent) {
            spent[0] += usd;
        }
        line.append(String.format(" usd=%.4f", usd));
        summary.add(line.toString());
        System.out.println("[output-gate-eval] " + line);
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
