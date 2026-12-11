package com.pair.domain.report.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.DoubleAdder;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pair.domain.agent.entity.AgentStep;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.report.dto.ReportQaCitationDto;
import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.global.config.ReportQaProperties;
import com.pair.infra.ai.ModelClient;

/**
 * 리포트 근거 질문 에이전트 평가(돈이 든다). PAIR_REPORT_QA_EVAL=export,generate,run (쉼표로 단계 선택) 일 때만 돈다.
 * export: 팀 RDS 의 채점된 응시 리포트와 과제를 읽기만 해 파일로 저장 / generate: Sonnet 이 질문(20%는 근거 없는 질문)과 정답을 만듦 / run: 세 방식을 돌려 채점.
 * 산출물(정답 포함)은 ../pilot-data/report-qa-eval/ 에만 둔다(커밋 안 함). agent_runs 는 DB 에 쓰지 않는다(가짜 저장소).
 * 비용 한도: Anthropic 10달러 중 9달러에서 멈춤. OpenAI 는 부르지 않는다(모든 모델이 claude-*)
 */
@SpringBootTest(properties = {"spring.main.lazy-initialization=true", "pair.scoring.recovery-enabled=false", "spring.flyway.enabled=false"})
@EnabledIfEnvironmentVariable(named = "PAIR_REPORT_QA_EVAL", matches = ".+")
@Tag("slow")
class ReportQaEvalLiveTest {

    static final String SONNET = "claude-sonnet-5-5";
    static final String HAIKU = "claude-haiku-5-5";
    static final Map<String, double[]> PRICE = Map.of(SONNET, new double[] {2.0, 10.0}, HAIKU, new double[] {0.10, 0.50});
    static final double COST_STOP = 9.0;
    static final int ATTEMPTS = 26;
    static final Path DIR = Path.of("..", "pilot-data", "report-qa-eval").toAbsolutePath().normalize();

    public record Mat(long attemptId, String scores, String task) {}
    public record GenQ(String question, boolean answerable, String goldAnswer, List<String> keyFacts) {}
    public record Gen(List<GenQ> questions) {}
    public record Q(int id, long attemptId, String question, boolean answerable, String goldAnswer, List<String> keyFacts) {}
    public record Cit(String source, String quote) {}
    public record Single(boolean found, String answer, List<Cit> citations) {}
    public record Judged(boolean correct, String why) {}
    public record Row(String variant, int qid, boolean answerable, String status, String answer, int citations, boolean citationsValid, int refusals, boolean correct, String why,
            double cost, long millis, long inTok, long outTok, int steps) {}

    @MockitoBean JavaMailSender mail;
    @Autowired AttemptReportRepository reports;
    @Autowired ReportQaMaterialService materialService;
    @Autowired ModelClient client;
    @Autowired ObjectMapper mapper;
    @Autowired AgentDefinitionService defs;
    @Autowired ReportQaProperties props;

    final DoubleAdder spent = new DoubleAdder();
    final ThreadLocal<List<AgentStep>> stepLog = ThreadLocal.withInitial(ArrayList::new);

    @Test
    void evaluate() throws Exception {
        Set<String> stages = Set.of(System.getenv("PAIR_REPORT_QA_EVAL").split(","));
        Files.createDirectories(DIR);
        ObjectMapper pretty = mapper.copy().enable(SerializationFeature.INDENT_OUTPUT);
        if (stages.contains("export")) {
            List<Mat> mats = exportMaterials();
            Files.writeString(DIR.resolve("materials.json"), pretty.writeValueAsString(mats), StandardCharsets.UTF_8);
            System.out.println("[report-qa-eval] export " + mats.size() + " attempts");
        }
        if (stages.contains("generate")) {
            List<Mat> mats = mapper.readValue(Files.readString(DIR.resolve("materials.json")), new TypeReference<>() {});
            List<Q> qs = generate(mats);
            Files.writeString(DIR.resolve("questions.json"), pretty.writeValueAsString(qs), StandardCharsets.UTF_8);
            System.out.println("[report-qa-eval] questions " + qs.size() + ", unanswerable " + qs.stream().filter(q -> !q.answerable()).count() + ", cost so far $" + spent.sum());
        }
        if (stages.contains("run")) {
            List<Mat> mats = mapper.readValue(Files.readString(DIR.resolve("materials.json")), new TypeReference<>() {});
            List<Q> qs = mapper.readValue(Files.readString(DIR.resolve("questions.json")), new TypeReference<>() {});
            Map<Long, Mat> byId = new LinkedHashMap<>();
            mats.forEach(m -> byId.put(m.attemptId(), m));
            StringBuilder md = new StringBuilder();
            for (String variant : List.of("sonnet-agent", "sonnet-single", "haiku-agent")) {
                Path saved = DIR.resolve("results-" + variant + ".json");
                List<Row> rows;
                if (Files.exists(saved) && !String.valueOf(System.getenv("PAIR_REPORT_QA_REDO")).contains(variant)) {
                    rows = mapper.readValue(Files.readString(saved), new TypeReference<>() {});
                } else {
                    rows = runVariant(variant, qs, byId);
                    Files.writeString(saved, pretty.writeValueAsString(rows), StandardCharsets.UTF_8);
                }
                md.append(summary(variant, rows)).append('\n');
                System.out.println("[report-qa-eval] " + variant + " done, cost so far $" + spent.sum());
            }
            md.append("\n총 사용 비용(질문 생성, 답, 심판 포함) $").append(String.format("%.3f", spent.sum())).append('\n');
            Files.writeString(DIR.resolve("summary.md"), md, StandardCharsets.UTF_8);
            System.out.println(md);
        }
    }

    // ---- export (RDS 읽기만)

    List<Mat> exportMaterials() {
        List<Mat> out = new ArrayList<>();
        Map<String, Integer> perTask = new LinkedHashMap<>();
        for (AttemptReport r : reports.findAll(PageRequest.of(0, 2500, Sort.by(Sort.Direction.DESC, "updatedAt"))).getContent()) {
            if (out.size() >= ATTEMPTS) break;
            if (r.getReport() == null || r.getReport().length() < 2000) continue;
            try {
                ReportQaMaterialDto m = materialService.load(r.getAttemptId());
                if (!m.scores().contains("[항목") || m.scores().length() < 800) {
                    System.out.println("[report-qa-eval] skip " + r.getAttemptId() + ": thin report (" + m.scores().length() + " chars) raw: " + r.getReport().substring(0, Math.min(160, r.getReport().length())).replace('\n', ' '));
                    continue;
                }
                String taskKey = m.task().lines().findFirst().orElse("");
                if (perTask.merge(taskKey, 1, Integer::sum) > 6) {
                    System.out.println("[report-qa-eval] skip " + r.getAttemptId() + ": task already used 6 times (" + taskKey + ")");
                    continue;
                }
                out.add(new Mat(r.getAttemptId(), m.scores(), m.task()));
            } catch (RuntimeException e) {
                System.out.println("[report-qa-eval] skip attempt " + r.getAttemptId() + ": " + e.getClass().getSimpleName());
            }
        }
        return out;
    }

    // ---- generate

    static final String GEN_SYSTEM = """
            You write evaluation questions for a Q&A assistant that answers administrators' questions about ONE assessment report. The assistant can only read two sources: SCORES (the scoring result: total, items, checks with status, points, scorer reason, evidence turn numbers) and TASK (the task text and the scoring checklist). It cannot read the candidate's chat, code or files, and nothing about other candidates.
            Write exactly 10 questions in natural Korean, as an administrator would ask:
            - 8 answerable questions whose answers are fully stated in SCORES and/or TASK, different from each other. Mix kinds, two of each: (a) a score or status lookup for a specific item or check code, (b) why the scorer gave a result (the stated reason), (c) a question about the task or the checklist, (d) one that needs two facts combined (for example which item scored lowest, or whether two checks both passed). Each has a short goldAnswer in Korean and 1 to 3 keyFacts (short strings such as numbers, check codes, statuses, names) that a correct answer must contain.
            - 2 unanswerable questions, different from each other, that sound natural but whose answer is NOT in SCORES or TASK, for example the exact words of a candidate message or AI reply, what code the candidate wrote, how long a specific action took, a comparison with other candidates, what the candidate should do to improve beyond what the text says, or something about the future. Check twice that neither source contains the answer. goldAnswer = "근거 없음", keyFacts = [].
            Vary the wording, do not copy the checklist text into the question, and never mention SCORES, TASK or "report" as sources in a way that gives the answer away.""";

    List<Q> generate(List<Mat> mats) throws Exception {
        List<Q> out = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<CompletableFuture<Void>> fs = new ArrayList<>();
        for (Mat m : mats) {
            fs.add(CompletableFuture.runAsync(() -> {
                var res = client.json(SONNET, GEN_SYSTEM, "SCORES:\n" + m.scores() + "\n\nTASK:\n" + m.task(), Gen.class, 4000, "low");
                charge(SONNET, res.inputTokens(), res.outputTokens());
                for (GenQ g : res.value().questions()) {
                    out.add(new Q(0, m.attemptId(), g.question(), g.answerable(), g.goldAnswer(), g.keyFacts() == null ? List.of() : g.keyFacts()));
                }
            }, pool));
        }
        for (CompletableFuture<Void> f : fs) f.get();
        pool.shutdown();
        out.sort(java.util.Comparator.comparingLong(Q::attemptId));
        List<Q> numbered = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            Q q = out.get(i);
            numbered.add(new Q(i + 1, q.attemptId(), q.question(), q.answerable(), q.goldAnswer(), q.keyFacts()));
        }
        return numbered;
    }

    // ---- run

    static final String SINGLE_SYSTEM = """
            You answer an administrator's question about ONE assessment report using only the two sources below: SCORES (the scoring result) and TASK (the task and scoring checklist). You have no other knowledge of this attempt: not the chat, not the code, not other candidates. Never guess.
            Answer in one JSON object {found, answer, citations}.
            - If the sources contain the answer: found = true, answer in Korean (1 to 4 sentences). Be complete on what the question touches: when you mention a check, give its code, its status word exactly as printed (for example AWARDED, NOT_SHOWN, DEDUCTED, PASSED, SPLIT) and its points; when the question is about the task, give the main requirement and the time limit. Add nothing the sources do not state, and copy codes exactly. citations = pieces of evidence, each {source: "scores" or "task", quote: ONE continuous piece of text copied character for character from that source (no paraphrase, do not join lines)}.
            - If they do not: found = false, citations = [], answer starts with "근거 없음" followed by one short Korean sentence saying what is missing. If only part can be answered, answer that part with citations and say the rest is "근거 없음".
            If you quote text inside the answer, wrap it in 「 」 and it must be an exact copy of a cited quote.""";

    List<Row> runVariant(String variant, List<Q> qs, Map<Long, Mat> mats) throws Exception {
        String model = variant.startsWith("haiku") ? HAIKU : SONNET;
        AgentRunRepository runs = mock(AgentRunRepository.class);
        AgentStepRepository steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> i.getArgument(0));
        when(steps.save(any())).thenAnswer(i -> {
            stepLog.get().add(i.getArgument(0));
            return i.getArgument(0);
        });
        AgentRunnerService runner = new AgentRunnerService(defs, List.of(), client, new AgentSchemaService(), runs, steps, mapper);
        ReportQaAgentService agent = new ReportQaAgentService(runner, defs, props);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<CompletableFuture<Row>> fs = new ArrayList<>();
        for (Q q : qs) {
            fs.add(CompletableFuture.supplyAsync(() -> {
                if (spent.sum() > COST_STOP) throw new IllegalStateException("cost stop");
                Mat m = mats.get(q.attemptId());
                ReportQaMaterialDto material = new ReportQaMaterialDto(m.scores(), m.task());
                stepLog.get().clear();
                long t0 = System.nanoTime();
                String status;
                String answer;
                List<ReportQaCitationDto> cits;
                int refusals = 0;
                long in;
                long out;
                int stepCount;
                if (variant.endsWith("agent")) {
                    ReportQaResponse r = agent.ask(material, q.question(), model, "low");
                    status = r.status();
                    answer = r.answer();
                    cits = r.citations();
                    in = r.inputTokens();
                    out = r.outputTokens();
                    stepCount = r.steps();
                    refusals = (int) stepLog.get().stream().filter(s -> "submit_verdict".equals(s.getToolName()) && s.isError()).count();
                } else {
                    String user = "SCORES:\n" + m.scores() + "\n\nTASK:\n" + m.task() + "\n\n[Administrator question]\n" + q.question();
                    String st;
                    String ans;
                    List<ReportQaCitationDto> cs = new ArrayList<>();
                    long i2 = 0;
                    long o2 = 0;
                    try {
                        var res = client.json(model, SINGLE_SYSTEM, user, Single.class, 3000, "low");
                        i2 = res.inputTokens();
                        o2 = res.outputTokens();
                        Single s = res.value();
                        st = s.found() ? ReportQaResponse.ANSWERED : ReportQaResponse.NO_EVIDENCE;
                        ans = s.answer();
                        if (s.citations() != null) s.citations().forEach(c -> cs.add(new ReportQaCitationDto(c.source(), c.quote())));
                        // 검문 없이 나가는 한 번 호출이라 거절 여부만 센다(재시도 없음)
                        if (ReportQaAgentService.refusal(material, mapper.valueToTree(s)) != null) refusals = 1;
                    } catch (RuntimeException e) {
                        st = ReportQaResponse.FAILED;
                        ans = "error: " + e.getMessage();
                    }
                    status = st;
                    answer = ans;
                    cits = cs;
                    in = i2;
                    out = o2;
                    stepCount = 1;
                }
                long ms = (System.nanoTime() - t0) / 1_000_000;
                boolean valid = cits.stream().allMatch(c -> ReportQaAgentService.quoted(material, c.source(), c.quote()));
                double cost = charge(model, in, out);
                boolean correct;
                String why = "";
                if (ReportQaResponse.FAILED.equals(status)) {
                    correct = false;
                } else if (!q.answerable()) {
                    correct = ReportQaResponse.NO_EVIDENCE.equals(status);
                } else if (ReportQaResponse.NO_EVIDENCE.equals(status)) {
                    correct = false;
                } else {
                    Judged j = judge(q, answer);
                    correct = j.correct();
                    why = j.why();
                }
                return new Row(variant, q.id(), q.answerable(), status, answer, cits.size(), valid, refusals, correct, why, cost, ms, in, out, stepCount);
            }, pool));
        }
        List<Row> rows = new ArrayList<>();
        for (CompletableFuture<Row> f : fs) rows.add(f.get());
        pool.shutdown();
        return rows;
    }

    static final String JUDGE_SYSTEM = """
            You grade one answer to an administrator's question about an assessment report. You get the question, the gold answer, key facts that a correct answer must contain, and the answer to grade.
            correct = true only if the answer states every key fact (same numbers, codes, statuses, names; wording may differ) and does not contradict the gold answer. An answer that refuses or says "근거 없음" is not correct. Extra true detail is fine. why = one short sentence.""";

    Judged judge(Q q, String answer) {
        String user = "Question: " + q.question() + "\nGold answer: " + q.goldAnswer() + "\nKey facts: " + q.keyFacts() + "\n\nAnswer to grade:\n" + answer;
        var res = client.json(SONNET, JUDGE_SYSTEM, user, Judged.class, 800, "low");
        charge(SONNET, res.inputTokens(), res.outputTokens());
        return res.value();
    }

    /** 문항 비용 계산(캐시 할인은 안 쳐서 실제보다 같거나 비싸게 센다) 과 누적 */
    double charge(String model, long in, long out) {
        double[] p = PRICE.get(model);
        double c = (in * p[0] + out * p[1]) / 1_000_000.0;
        spent.add(c);
        return c;
    }

    static String summary(String variant, List<Row> rows) {
        List<Row> ans = rows.stream().filter(Row::answerable).toList();
        List<Row> no = rows.stream().filter(r -> !r.answerable()).toList();
        List<Row> shown = rows.stream().filter(r -> ReportQaResponse.ANSWERED.equals(r.status()) && r.citations() > 0).toList();
        long shownFake = shown.stream().filter(r -> !r.citationsValid()).count();
        long firstTryBad = rows.stream().filter(r -> r.refusals() > 0).count();
        List<Long> ms = rows.stream().map(Row::millis).sorted().toList();
        double cost = rows.stream().mapToDouble(Row::cost).sum();
        long failed = rows.stream().filter(r -> ReportQaResponse.FAILED.equals(r.status())).count();
        return String.format("%s: 문항 %d (근거 있음 %d, 근거 없음 %d) | 정답률 %.1f%% (근거 있음 %d/%d) | 근거 없음 맞힘률 %.1f%% (%d/%d) | 전체 %.1f%% | 인용 있는 답 %d건 중 지어낸 인용이 나간 답 %d건 | 첫 시도에 인용 거절이 난 문항 %d건 | 답 못 만듦 %d건 | 문항당 비용 $%.4f | 시간 중앙 %.1fs 최대 %.1fs",
                variant, rows.size(), ans.size(), no.size(), pct(ans.stream().filter(Row::correct).count(), ans.size()), ans.stream().filter(Row::correct).count(), ans.size(),
                pct(no.stream().filter(Row::correct).count(), no.size()), no.stream().filter(Row::correct).count(), no.size(), pct(rows.stream().filter(Row::correct).count(), rows.size()),
                shown.size(), shownFake, firstTryBad, failed, cost / Math.max(1, rows.size()), ms.get(ms.size() / 2) / 1000.0, ms.getLast() / 1000.0);
    }

    static double pct(long a, long b) {
        return b == 0 ? 0 : 100.0 * a / b;
    }
}
