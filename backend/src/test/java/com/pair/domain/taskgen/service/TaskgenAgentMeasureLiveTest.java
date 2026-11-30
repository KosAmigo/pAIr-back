package com.pair.domain.taskgen.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.AltSolutionDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.global.config.AgentProperties;
import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.ModelClient;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.LocalJvmRunner;

/**
 * 실측(돈이 든다, 꺼 둠): 이미 만들어 둔 과제(taskgen-runs 폴더)로 "AI 단독 풀이" 한 번 호출 대 에이전트를 비교한다.
 * 켜는 법: PAIR_LIVE_AI=1, OPENAI_API_KEY, PAIR_MEASURE_ROOT=…/taskgen-runs, PAIR_MEASURE_OUT=결과를 쓸 파일.
 * PAIR_MEASURE_BIZ, PAIR_MEASURE_DEV 에 쉼표로 과제 폴더(루트 기준)를 준다.
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_LIVE_AI", matches = "1")
class TaskgenAgentMeasureLiveTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final StringBuilder OUT = new StringBuilder();

    private final TaskGenProperties props = new TaskGenProperties(null, null, null, null, null);
    private final PairProperties pair = new PairProperties(null, new PairProperties.Assistant("openai", "gpt-6-luna", 8000, "low", 40, 1000,
            "당신은 개발 및 기획 과제를 돕는 AI 어시스턴트입니다. 사용자가 대화에 직접 붙여 넣은 내용만 볼 수 있습니다. 한국어로 간결하고 정확하게 답하세요."),
            null, null, new PairProperties.Run(60), null, null);
    private final ModelClient model = new ModelClient(props, new AiKeyProperties(System.getenv("OPENAI_API_KEY"), ""));
    private final CodeRunner runner = new LocalJvmRunner(pair);

    private static <T> T repo(Class<T> type) {
        T r = mock(type);
        when(((org.springframework.data.repository.CrudRepository<Object, Object>) r).save(any())).thenAnswer(i -> i.getArgument(0));
        return r;
    }

    private SoloAgentService soloAgent() {
        var defs = new AgentDefinitionService(JSON);
        var run = new AgentRunnerService(defs, List.of(), model, new AgentSchemaService(), repo(AgentRunRepository.class), repo(AgentStepRepository.class), JSON);
        return new SoloAgentService(run, defs, new AgentProperties(null, new AgentProperties.Flag(true)), pair);
    }

    private static double lunaCost(long in, long out) {
        return in * 0.10 / 1e6 + out * 0.50 / 1e6;
    }

    private static double solCost(long in, long out) {
        return in * 2.0 / 1e6 + out * 10.0 / 1e6;
    }

    private static void log(String s) {
        System.out.println("[measure] " + s);
        OUT.append(s).append('\n');
    }

    @Test
    void measure() throws Exception {
        Path root = Path.of(System.getenv("PAIR_MEASURE_ROOT"));
        try {
            for (String d : csv("PAIR_MEASURE_BIZ")) bizTask(root.resolve(d));
            for (String d : csv("PAIR_MEASURE_DEV")) devTask(root.resolve(d));
        } finally {
            String out = System.getenv("PAIR_MEASURE_OUT");
            if (out != null && !out.isBlank()) Files.writeString(Path.of(out), OUT.toString(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> csv(String env) {
        String v = System.getenv(env);
        return v == null || v.isBlank() ? List.of() : List.of(v.split(","));
    }

    // ── 비개발 ─────────────────────────────

    private void bizTask(Path dir) throws Exception {
        BizDraftDto d = loadBiz(dir);
        int minutes = JSON.readTree(dir.resolve("task.json").toFile()).path("timeLimitMin").asInt(40);
        AiLimitsDto limits = AiLimitsDto.forMinutes(minutes);
        log("## BIZ " + dir.getFileName() + " (" + minutes + "분, 제한 " + limits + ", 자료 " + BizSoloSolveService.materials(d).stream().map(m -> m.path() + ":" + m.text().length()).toList() + ")");
        var old = new BizSoloSolveService(model, props, pair, null).run(d, limits);
        log("- 한 번 풀이: " + old.check().detail().replaceAll("\\s+", " ") + " | 토큰 " + old.inputTokens() + "/" + old.outputTokens() + " | $" + String.format("%.4f", lunaCost(old.inputTokens(), old.outputTokens())));
        var ag = soloAgent();
        long t = System.currentTimeMillis();
        var s = ag.solveBiz(d, limits);
        var res = new BizSoloSolveService(model, props, pair, ag);
        log("- 에이전트: decided=" + s.solve().decided() + " reason=" + s.solve().reason() + " 질문 " + s.solve().questions() + " 읽은 파일 " + s.solve().readFiles() + " 모델호출 " + s.solve().steps() + " 도구 " + s.solve().toolCalls()
                + " 토큰 " + s.solve().inputTokens() + "/" + s.solve().outputTokens() + " $" + String.format("%.4f", lunaCost(s.solve().inputTokens(), s.solve().outputTokens())) + " " + (System.currentTimeMillis() - t) / 1000 + "초 답 "
                + s.items().stream().map(i -> i.no() + ":" + i.answer()).toList());
    }

    private BizDraftDto loadBiz(Path dir) throws IOException {
        JsonNode task = JSON.readTree(dir.resolve("task.json").toFile());
        JsonNode rep = JSON.readTree(dir.resolve("files/_gen/report.json").toFile());
        JsonNode qs = JSON.readTree(dir.resolve("questions.json").toFile());
        List<String> desc = lines(task.path("description"));
        List<String> reqs = lines(task.path("requirements"));
        List<BizDraftDto.DocDraft> docs = new ArrayList<>();
        List<DevDraftDto.FileDraft> csvs = new ArrayList<>();
        Path files = dir.resolve("files");
        try (Stream<Path> w = Files.walk(files.resolve("자료"))) {
            for (Path p : w.filter(Files::isRegularFile).sorted().toList()) {
                String rel = files.relativize(p).toString().replace('\\', '/');
                if (rel.endsWith(".pdf")) {
                    try (var doc = Loader.loadPDF(Files.readAllBytes(p))) {
                        List<String> pages = new ArrayList<>();
                        var st = new PDFTextStripper();
                        for (int i = 1; i <= doc.getNumberOfPages(); i++) {
                            st.setStartPage(i);
                            st.setEndPage(i);
                            pages.add(st.getText(doc).strip());
                        }
                        docs.add(new BizDraftDto.DocDraft(rel, pages));
                    }
                } else if (rel.endsWith(".csv")) {
                    csvs.add(new DevDraftDto.FileDraft(rel, Files.readString(p, StandardCharsets.UTF_8)));
                }
            }
        }
        JsonNode tr = rep.path("details").path("trap");
        var trap = new BizDraftDto.Trap(tr.path("description").asText(""), tr.path("evidence").asText(""), tr.path("correctConclusion").asText(""), tr.path("wrongConclusion").asText(""));
        List<BizDraftDto.QuestionDraft> questions = new ArrayList<>();
        for (JsonNode q : qs) {
            if (!"TASK".equals(q.path("stage").asText())) continue;
            boolean single = "SINGLE".equals(q.path("type").asText());
            List<BizDraftDto.Choice> ch = new ArrayList<>();
            for (JsonNode c : q.path("choices")) ch.add(new BizDraftDto.Choice(c.path("content").asText(), c.path("correct").asBoolean()));
            List<String> acc = new ArrayList<>();
            for (JsonNode a : q.path("accepted")) acc.add(a.asText());
            questions.add(new BizDraftDto.QuestionDraft(single ? BizDraftDto.Type.SINGLE : BizDraftDto.Type.SHORT, q.path("content").asText(), ch, acc, "", List.of(), List.of()));
        }
        return new BizDraftDto(task.path("title").asText(), "", dir.getFileName().toString(), task.path("category").asText(), desc, reqs, List.of(), docs, csvs, "", trap, questions,
                null, null, null);
    }

    private static List<String> lines(JsonNode n) {
        List<String> out = new ArrayList<>();
        if (n.isArray()) n.forEach(x -> out.add(x.asText()));
        else if (!n.isMissingNode() && !n.isNull()) out.add(n.asText());
        return out;
    }

    // ── 개발 ─────────────────────────────

    private void devTask(Path dir) throws Exception {
        DevDraftDto d = loadDev(dir);
        int minutes = JSON.readTree(dir.resolve("task.json").toFile()).path("timeLimitMin").asInt(40);
        AiLimitsDto limits = AiLimitsDto.forMinutes(minutes);
        log("## DEV " + dir.getFileName() + " (" + minutes + "분, 제한 " + limits + ", 파일 " + SoloSolveService.materials(d).stream().map(m -> m.path() + ":" + m.text().length()).toList() + ")");
        var old = new SoloSolveService(model, props, pair, runner).run(d, limits);
        log("- 한 번 풀이: " + old.check().detail().replaceAll("\\s+", " ").substring(0, Math.min(260, old.check().detail().length())) + " | 토큰 " + old.inputTokens() + "/" + old.outputTokens() + " | $"
                + String.format("%.4f", lunaCost(old.inputTokens(), old.outputTokens())));
        var ag = soloAgent();
        long t = System.currentTimeMillis();
        var s = ag.solveDev(d, limits, runner);
        var graded = new SoloSolveService(model, props, pair, runner, ag).run(d, limits); // 같은 에이전트로 채점까지(비용은 위 s 와 따로 한 번 더 든다)
        log("- 에이전트: decided=" + s.solve().decided() + " reason=" + s.solve().reason() + " 질문 " + s.solve().questions() + " 읽은 파일 " + s.solve().readFiles() + " 모델호출 " + s.solve().steps() + " 도구 " + s.solve().toolCalls()
                + " 토큰 " + s.solve().inputTokens() + "/" + s.solve().outputTokens() + " $" + String.format("%.4f", lunaCost(s.solve().inputTokens(), s.solve().outputTokens())) + " " + (System.currentTimeMillis() - t) / 1000
                + "초 고친 파일 " + s.files().keySet());
        log("- 에이전트 채점: " + graded.check().detail().replaceAll("\\s+", " ").substring(0, Math.min(260, graded.check().detail().length())));
    }

    private DevDraftDto loadDev(Path dir) throws IOException {
        JsonNode task = JSON.readTree(dir.resolve("task.json").toFile());
        Path files = dir.resolve("files");
        List<DevDraftDto.FileDraft> start = new ArrayList<>(), hidden = new ArrayList<>(), solution = new ArrayList<>();
        try (Stream<Path> w = Files.walk(files)) {
            for (Path p : w.filter(Files::isRegularFile).sorted().toList()) {
                String rel = files.relativize(p).toString().replace('\\', '/');
                if (rel.startsWith("_gen/")) {
                    if (rel.startsWith("_gen/solution/") && rel.endsWith(".java.txt")) {
                        solution.add(new DevDraftDto.FileDraft(rel.substring("_gen/solution/".length(), rel.length() - 4), Files.readString(p, StandardCharsets.UTF_8)));
                    }
                    continue;
                }
                if (rel.equals("answer.md")) continue;
                String text = Files.readString(p, StandardCharsets.UTF_8);
                if (rel.endsWith("HiddenTest.java") && !rel.startsWith("test/") && !rel.startsWith("src/")) hidden.add(new DevDraftDto.FileDraft("test/" + rel, text));
                else if (rel.startsWith("src/") || rel.startsWith("test/") || rel.equals("NOTES.md")) start.add(new DevDraftDto.FileDraft(rel, text));
            }
        }
        return new DevDraftDto(task.path("title").asText(), "", dir.getFileName().toString(), task.path("category").asText(), lines(task.path("description")), lines(task.path("requirements")),
                "", start, hidden, solution);
    }
}
