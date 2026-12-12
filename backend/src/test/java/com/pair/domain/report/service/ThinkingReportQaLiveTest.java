package com.pair.domain.report.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.entity.AgentRun;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.ReportQaProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.ModelClient;

/**
 * 리포트 근거 질문 에이전트에서 생각 블록 보존(pair.ai.keep-thinking)과 thinking 요청(pair.ai.request-thinking)을 조건별로 견준다(유료, Anthropic 만).
 * 조건: A 현재(버림), B 보존만, C 보존 + thinking 요청, D 버림 + thinking 요청.
 * 켜는 법: PAIR_THINKING_QA=1, ANTHROPIC_API_KEY, PAIR_THINKING_QA_DIR(materials.json 과 questions.json 이 있는 폴더, 읽기만),
 * PAIR_THINKING_QA_OUT(결과 폴더), PAIR_THINKING_QA_CONDS(기본 A,B), PAIR_THINKING_QA_EFFORT(기본 low), PAIR_THINKING_QA_LIMIT(문항 수 상한), PAIR_THINKING_QA_MAX_USD(에이전트 비용 합계 상한, 기본 6)
 * 문항마다 조건을 차례로 돌리고 순서는 문항 번호로 돌려 가며 바꾼다(앞 조건이 쓴 캐시를 뒤 조건이 읽는 쏠림을 나눔). 정답은 원래 평가와 같은 Sonnet 심판이 가린다.
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_THINKING_QA", matches = "1")
class ThinkingReportQaLiveTest {

    static final String SONNET = "claude-sonnet-5-5";
    static final double IN = 2.0;
    static final double CACHED = 0.2;
    static final double WRITE = 2.5;
    static final double OUT = 10.0;
    static final ObjectMapper JSON = new ObjectMapper();

    public record Mat(long attemptId, String scores, String task) {}
    public record Q(int id, long attemptId, String question, boolean answerable, String goldAnswer, List<String> keyFacts) {}
    public record Judged(boolean correct, String why) {}

    record Row(String cond, int qid, boolean answerable, String status, boolean correct, int steps, int toolCalls, long in, long out, long cached, long written, double cost,
            long millis) {}

    static final String JUDGE_SYSTEM = """
            You grade one answer to an administrator's question about an assessment report. You get the question, the gold answer, key facts that a correct answer must contain, and the answer to grade.
            correct = true only if the answer states every key fact (same numbers, codes, statuses, names; wording may differ) and does not contradict the gold answer. An answer that refuses or says "근거 없음" is not correct. Extra true detail is fine. why = one short sentence.""";

    private final Map<String, AtomicInteger> thinkingSteps = new LinkedHashMap<>();

    private ModelClient client(String cond, boolean keep, boolean request) {
        var keys = new AiKeyProperties("", System.getenv("ANTHROPIC_API_KEY"));
        var props = new TaskGenProperties(null, null, "medium", 48000, null, null, null, null, null, null, null, null, null, "high");
        var counter = thinkingSteps.computeIfAbsent(cond, c -> new AtomicInteger());
        return new ModelClient(props, keys, keep, request) {
            @Override
            public StepResult step(String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
                StepResult r = super.step(model, system, messages, tools, maxTokens, effort);
                if (r.raw() != null) counter.incrementAndGet();
                return r;
            }
        };
    }

    private static double cost(long in, long out, long cached, long written) {
        return ((in - cached - written) * IN + cached * CACHED + written * WRITE + out * OUT) / 1_000_000.0;
    }

    @Test
    void compare() throws Exception {
        Path dir = Path.of(System.getenv("PAIR_THINKING_QA_DIR"));
        Path out = Path.of(System.getenv().getOrDefault("PAIR_THINKING_QA_OUT", "build/thinking-qa"));
        Files.createDirectories(out);
        int limit = Integer.parseInt(System.getenv().getOrDefault("PAIR_THINKING_QA_LIMIT", "100000"));
        double maxUsd = Double.parseDouble(System.getenv().getOrDefault("PAIR_THINKING_QA_MAX_USD", "6"));
        String effort = System.getenv().getOrDefault("PAIR_THINKING_QA_EFFORT", "low");
        List<String> conds = List.of(System.getenv().getOrDefault("PAIR_THINKING_QA_CONDS", "A,B").split(","));
        List<Mat> mats = JSON.readValue(Files.readString(dir.resolve("materials.json")), new TypeReference<>() {});
        List<Q> qs = JSON.readValue(Files.readString(dir.resolve("questions.json")), new TypeReference<>() {});
        Map<Long, Mat> byId = new LinkedHashMap<>();
        mats.forEach(m -> byId.put(m.attemptId(), m));
        if (qs.size() > limit) qs = qs.subList(0, limit);

        ThreadLocal<AgentRun> lastRun = new ThreadLocal<>();
        AgentRunRepository runs = mock(AgentRunRepository.class);
        AgentStepRepository steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> {
            lastRun.set(i.getArgument(0));
            return i.getArgument(0);
        });
        when(steps.save(any())).thenAnswer(i -> i.getArgument(0));
        var defs = new AgentDefinitionService(JSON);
        Map<String, ReportQaAgentService> agents = new LinkedHashMap<>();
        for (String c : conds) {
            boolean keep = c.equals("B") || c.equals("C");
            boolean request = c.equals("C") || c.equals("D");
            ModelClient mc = client(c, keep, request);
            agents.put(c, new ReportQaAgentService(new AgentRunnerService(defs, List.of(), mc, new AgentSchemaService(), runs, steps, JSON), defs,
                    new ReportQaProperties("on", null, null, null, null, null, null, null)));
        }
        ModelClient judgeClient = client("judge", false, false);

        List<Row> rows = new ArrayList<>();
        double[] spent = {0};
        double[] judgeSpent = {0};
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<CompletableFuture<List<Row>>> fs = new ArrayList<>();
        for (Q q : qs) {
            fs.add(CompletableFuture.supplyAsync(() -> {
                if (spent[0] > maxUsd) return List.<Row>of();
                Mat m = byId.get(q.attemptId());
                var material = new ReportQaMaterialDto(m.scores(), m.task());
                List<String> order = new ArrayList<>(conds);
                java.util.Collections.rotate(order, q.id());
                List<Row> done = new ArrayList<>();
                for (String cond : order) {
                    long t0 = System.nanoTime();
                    ReportQaResponse r = agents.get(cond).ask(material, q.question(), SONNET, effort);
                    long ms = (System.nanoTime() - t0) / 1_000_000;
                    AgentRun run = lastRun.get();
                    long cached = run == null ? 0 : run.getCachedInputTokens();
                    long written = run == null ? 0 : run.getCacheWriteInputTokens();
                    double c = cost(r.inputTokens(), r.outputTokens(), cached, written);
                    boolean correct;
                    if (ReportQaResponse.FAILED.equals(r.status())) {
                        correct = false;
                    } else if (!q.answerable()) {
                        correct = ReportQaResponse.NO_EVIDENCE.equals(r.status());
                    } else if (ReportQaResponse.NO_EVIDENCE.equals(r.status())) {
                        correct = false;
                    } else {
                        String user = "Question: " + q.question() + "\nGold answer: " + q.goldAnswer() + "\nKey facts: " + q.keyFacts() + "\n\nAnswer to grade:\n" + r.answer();
                        try {
                            var res = judgeClient.json(SONNET, JUDGE_SYSTEM, user, Judged.class, 4000, "low");
                            correct = res.value().correct();
                            synchronized (judgeSpent) {
                                judgeSpent[0] += cost(res.inputTokens(), res.outputTokens(), 0, 0);
                            }
                        } catch (RuntimeException e) {
                            correct = false; // 심판이 답을 못 내면 오답으로 센다(두 조건에 똑같이 적용)
                            System.out.println("[thinking-qa] judge failed q" + q.id() + ": " + e.getMessage());
                        }
                    }
                    synchronized (spent) {
                        spent[0] += c;
                    }
                    done.add(new Row(cond, q.id(), q.answerable(), r.status(), correct, r.steps(), r.toolCalls(), r.inputTokens(), r.outputTokens(), cached, written, c, ms));
                }
                return done;
            }, pool));
        }
        for (var f : fs) rows.addAll(f.get());
        pool.shutdown();
        Files.writeString(out.resolve("qa-rows-" + String.join("", conds) + "-" + effort + ".json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(rows), StandardCharsets.UTF_8);
        for (String cond : conds) {
            var rs = rows.stream().filter(r -> r.cond().equals(cond)).toList();
            long ans = rs.stream().filter(Row::answerable).count();
            long ansOk = rs.stream().filter(r -> r.answerable() && r.correct()).count();
            long unans = rs.size() - ans;
            long unansOk = rs.stream().filter(r -> !r.answerable() && r.correct()).count();
            long failed = rs.stream().filter(r -> r.status().equals("FAILED")).count();
            System.out.println("[thinking-qa] " + cond + " effort=" + effort + " n=" + rs.size() + " 근거있음 " + ansOk + "/" + ans + " 근거없음 " + unansOk + "/" + unans + " FAILED=" + failed
                    + " steps/avg=" + String.format("%.2f", rs.stream().mapToInt(Row::steps).average().orElse(0))
                    + " in=" + rs.stream().mapToLong(Row::in).sum() + " out=" + rs.stream().mapToLong(Row::out).sum() + " cached=" + rs.stream().mapToLong(Row::cached).sum()
                    + " written=" + rs.stream().mapToLong(Row::written).sum() + " cost=$" + String.format("%.4f", rs.stream().mapToDouble(Row::cost).sum())
                    + " thinkingSteps=" + thinkingSteps.get(cond).get());
        }
        System.out.println("[thinking-qa] 에이전트 비용 합계 $" + String.format("%.4f", spent[0]) + ", 심판 비용 $" + String.format("%.4f", judgeSpent[0]));
    }
}
