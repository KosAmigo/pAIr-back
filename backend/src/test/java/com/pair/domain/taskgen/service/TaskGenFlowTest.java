package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Tag;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import com.pair.domain.task.exception.TaskNotFoundException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.global.security.HeaderCurrentUserResolver;
import com.fasterxml.jackson.databind.ObjectMapper;

/** 가짜 AI + 가짜 CodeRunner 로 생성 흐름(재생성, 저장, 실패 처리)과 API(권한, 동시 상한)를 확인한다 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("examtest")
@Tag("slow")
class TaskGenFlowTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("pair.taskgen.max-concurrent", () -> "2");
        r.add("pair.taskgen.min-free-heap-ratio", () -> "0"); // 테스트 JVM 의 힙 여유에 따라 작업을 못 집는 일이 없게(대기 순번 검사가 힙 상태에 흔들렸다)
        r.add("pair.taskgen.max-pick-per-tick", () -> "10");
        r.add("pair.taskgen.worker.enabled", () -> "true");
        r.add("pair.taskgen.pipeline", () -> "oneshot");
    }

    /** 미리 정한 순서대로 Draft 나 오류를 돌려주는 가짜 AI. gate 가 있으면 열릴 때까지 기다린다 */
    static class ScriptedAi implements TaskGenAiService {
        final Deque<Object> script = new ArrayDeque<>();
        final List<String> users = new ArrayList<>();
        /** "AI 혼자 바로 풀림" 검사 호출(SoloAnswerDto)은 따로 모은다. 준비된 풀이가 없으면 호출 실패 */
        final Deque<Object> soloScript = new ArrayDeque<>();
        final List<String> soloUsers = new ArrayList<>();
        volatile CountDownLatch gate;

        @Override
        @SuppressWarnings({"unchecked", "ResultOfMethodCallIgnored"}) // 제어용 래치는 풀릴 때까지만 기다리고 시간 초과 결과는 쓰지 않는다
        public synchronized <T> Output<T> generate(String model, String system, String user, Class<T> type) {
            if (type == com.pair.domain.taskgen.dto.SoloAnswerDto.class) {
                soloUsers.add(user);
                Object s = soloScript.poll();
                if (s instanceof RuntimeException e) throw e;
                if (s == null) throw new AiUnavailableException("준비된 풀이가 없습니다.");
                return new Output<>((T) s, 30, 20);
            }
            users.add(user);
            CountDownLatch g = gate;
            if (g != null) {
                try {
                    g.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            Object next = script.poll();
            if (next instanceof RuntimeException e) throw e;
            if (next == null) throw new AiUnavailableException("준비된 답이 없습니다.");
            return new Output<>((T) next, 1000, 2000);
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        ScriptedAi scriptedAi() {
            return new ScriptedAi();
        }

        @Bean
        @Primary
        TaskGenFixtures.FakeRunner fakeRunner() {
            return new TaskGenFixtures.FakeRunner();
        }

        /** 생성기는 전용 실행 장치를 받는다: 가짜 러너를 감싼다 */
        @Bean
        @Primary
        TaskGenRunService taskGenRunService(TaskGenFixtures.FakeRunner fake) {
            return new TaskGenRunService(fake, 4);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired com.pair.domain.taskgen.repository.TaskGenJobRepository jobRepo;
    @Autowired TaskGenJobService jobSvc;
    @MockitoBean JavaMailSender mail;
    @Autowired ScriptedAi ai;
    @Autowired CodeRunner runner;
    @Autowired DevTaskGeneratorService generator;
    @Autowired TaskDefRepository tasks;
    @Autowired TaskRepository records;
    @Autowired GeneratedTaskRepository writer;
    @Autowired ObjectMapper json;

    private final List<String> steps = new ArrayList<>();

    @BeforeEach
    void reset() throws InterruptedException {
        // 앞선 테스트의 작업이 아직 돌고 있으면(워커가 이미 집어 간 경우) 그 작업이 이 테스트의 AI 대본을 먹는다: 끝날 때까지 최대 5초 기다린다
        for (int i = 0; i < 50 && jobRepo.findAll().stream().anyMatch(j -> com.pair.domain.taskgen.entity.TaskGenJob.RUNNING.equals(j.getStatus()) || com.pair.domain.taskgen.entity.TaskGenJob.QUEUED.equals(j.getStatus())); i++) {
            jobSvc.tick();
            Thread.sleep(100);
        }
        ai.script.clear();
        ai.users.clear();
        ai.soloScript.clear();
        ai.soloUsers.clear();
        ai.gate = null;
        jobRepo.deleteAll(); // 앞선 테스트가 대기열에 남긴 작업이 이 테스트의 AI 호출을 가로채지 않게
        steps.clear();
        ((TaskGenFixtures.FakeRunner) runner).bugCaught = true;
    }

    private static DevDraftDto good(String code) {
        return TaskGenFixtures.edit(TaskGenFixtures.good(), b -> b.code(code));
    }

    private static DevDraftDto bad(String code) {
        return TaskGenFixtures.edit(TaskGenFixtures.badSolution(), b -> b.code(code));
    }

    private TaskGeneratorService.Outcome generate() {
        return generator.generate(TaskGenFixtures.form(), 1L, s -> steps.add(s.text()));
    }

    @Test
    @DisplayName("처음에 통과하면 AI 를 1번만 부르고 검수 전(HIDDEN)으로 저장한다")
    void passFirstTime() throws Exception {
        ai.script.add(good("flow-pass"));
        var o = generate();

        assertThat(o.passed()).isTrue();
        assertThat(o.attempts()).isEqualTo(1);
        assertThat(o.taskCode()).isEqualTo("flow-pass");
        assertThat(ai.users).hasSize(1);
        assertThat(steps).containsExactly("생성 중", "확인 중", "AI 단독 풀이 중", "저장 중");

        Task t = records.findByCode("flow-pass").orElseThrow();
        assertThat(t.getStatus()).isEqualTo(Task.Status.HIDDEN);
        assertThat(t.getPublishedAt()).isNull();
        assertThat(t.getCreatedBy()).isEqualTo(1L);
        assertThat(t.getTrack()).isEqualTo("DEV");
        assertThat(t.getUsage()).isEqualTo(Task.Usage.SELF);
        assertThat(t.getTimeLimitMin()).isEqualTo(60);
        assertThat(t.getDifficulty()).isEqualTo("어려움");
        assertThat(t.getCategory()).isEqualTo("장애 분석");
        assertThat(t.getSummary()).isEqualTo(good("x").summary());

        var report = json.readTree(writer.report("flow-pass"));
        assertThat(report.get("attempts").asInt()).isEqualTo(1);
        assertThat(report.get("passed").asBoolean()).isTrue();
        assertThat(report.get("inputTokens").asLong()).isEqualTo(1000);
        assertThat(report.get("outputTokens").asLong()).isEqualTo(2000);
        assertThat(report.get("checks")).hasSize(14);
        assertThat(report.get("checks").get(13).get("name").asText()).isEqualTo(SoloSolveService.NAME);
        assertThat(report.get("checks").get(12).get("ok").asBoolean()).isTrue();
        assertThat(report.get("checks").get(13).get("detail").asText()).contains("호출 실패");
        assertThat(report.get("details").get("judgmentPoints").get(0).get("basis").asText()).isEqualTo(TaskGenFixtures.JUDGMENT.basis());
        assertThat(report.get("details").get("hiddenFlaws").get(0).get("caughtBy").asText()).isEqualTo("couponOnce");
        assertThat(report.get("checks")).allSatisfy(c -> assertThat(c.get("level").asText()).isIn("fail", "warn"));
        assertThat(report.get("form").get("topic").asText()).isEqualTo("쿠폰 할인 계산");
    }

    @Test
    @DisplayName("20분 과제: 제한 시간 20, d4Minutes 는 비례해서 줄고, 난이도는 AI 가 아니라 제한 시간으로 정한다(20분=쉬움)")
    void twentyMinutesAndDifficultyByTime() {
        DevDraftDto g = good("flow-20min");
        ai.script.add(TaskGenFixtures.edit(g, TaskGenFixtures.Dev::hard));
        var form = new TaskGenRequest("DEV", "쿠폰 할인 계산", "쿠폰 중복 적용", "SELF", 20);
        generator.generate(form, 1L, s -> steps.add(s.text()));

        Task t = records.findByCode("flow-20min").orElseThrow();
        assertThat(t.getTimeLimitMin()).isEqualTo(20);
        assertThat(t.getDifficulty()).isEqualTo("쉬움");
        assertThat(tasks.get("flow-20min").d4Minutes()).containsExactly(6, 10, 13, 16);
        assertThat(ai.users.getFirst()).contains("제한 시간: 20분").doesNotContain("직군", "난이도");
    }

    private static DevDraftDto withCompetencies(DevDraftDto g, List<String> competencies) {
        return TaskGenFixtures.edit(g, b -> b.competencies(competencies));
    }

    private String settingsOf(String code) {
        return records.findByCode(code).orElseThrow().getSettings();
    }

    @Test
    @DisplayName("요청에 역량이 있으면 settings 와 확인 결과 form 에 그대로 저장하고, Draft 값은 쓰지 않는다")
    void requestCompetenciesSaved() throws Exception {
        ai.script.add(withCompetencies(good("flow-comp-req"), List.of("usage")));
        generator.generate(TaskGenFixtures.form().withCompetencies(List.of("control", "delegation")), 1L, s -> steps.add(s.text()));

        var settings = json.readTree(settingsOf("flow-comp-req"));
        assertThat(settings.get("competencies")).extracting(JsonNode::asText).containsExactly("control", "delegation");
        assertThat(settings.get("openFile").asText()).isEqualTo("test/shop/CartTest.java");
        assertThat(settings.has("d4Minutes")).isTrue();
        var report = json.readTree(writer.report("flow-comp-req"));
        assertThat(report.get("form").get("competencies")).extracting(JsonNode::asText).containsExactly("control", "delegation");
    }

    @Test
    @DisplayName("요청 역량이 비면 Draft 의 역량을 저장한다. 잘못된 key 는 버리고 2개까지만")
    void draftCompetenciesSaved() throws Exception {
        ai.script.add(withCompetencies(good("flow-comp-draft"), List.of("Potential", "nope", "potential", "usage", "control")));
        generator.generate(TaskGenFixtures.form(), 1L, s -> steps.add(s.text()));
        assertThat(json.readTree(settingsOf("flow-comp-draft")).get("competencies")).extracting(JsonNode::asText)
                .containsExactly("potential", "usage");
        assertThat(ai.users.getFirst()).doesNotContain("competencies");

        ai.script.add(withCompetencies(good("flow-comp-none"), List.of("nope")));
        generator.generate(TaskGenFixtures.form(), 1L, s -> steps.add(s.text()));
        assertThat(json.readTree(settingsOf("flow-comp-none")).get("competencies")).isEmpty();

        ai.script.add(good("flow-comp-null"));
        generator.generate(TaskGenFixtures.form(), 1L, s -> steps.add(s.text()));
        assertThat(json.readTree(settingsOf("flow-comp-null")).get("competencies")).isEmpty();
    }

    @Test
    @DisplayName("과제 콘솔 목록에 competencies 가 나온다 (손으로 만든 과제는 [])")
    void consoleListCompetencies() throws Exception {
        ai.script.add(withCompetencies(good("flow-comp-list"), List.of("decomposition")));
        generator.generate(TaskGenFixtures.form(), 1L, s -> steps.add(s.text()));
        String body = mvc.perform(as(get("/api/console/tasks"), "ADMIN")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for (var n : json.readTree(body)) {
            if (n.get("id").asText().equals("flow-comp-list")) assertThat(n.get("competencies")).extracting(JsonNode::asText).containsExactly("decomposition");
            else assertThat(n.get("competencies").isArray()).isTrue();
        }
    }

    @Test
    @DisplayName("요청 역량 검사: 정상은 통과(대소문자·중복 정리), 모르는 key 나 3개 이상은 400")
    void competenciesValidation() throws Exception {
        assertThat(TaskGenFixtures.form().validated().competencies()).isEmpty();
        assertThat(TaskGenFixtures.form().withCompetencies(List.of("Usage", "usage", "potential")).validated().competencies())
                .containsExactly("usage", "potential");
        assertThatThrownBy(() -> TaskGenFixtures.form().withCompetencies(List.of("nope")).validated())
                .isInstanceOf(com.pair.global.error.BadRequestException.class);
        assertThatThrownBy(() -> TaskGenFixtures.form().withCompetencies(List.of("usage", "control", "delivery")).validated())
                .isInstanceOf(com.pair.global.error.BadRequestException.class);

        mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("}", ",\"competencies\":[\"nope\"]}"))).andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("}", ",\"competencies\":[\"usage\",\"control\",\"delivery\"]}"))).andExpect(status().isBadRequest());
        String body = mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("}", ",\"competencies\":[\"usage\",\"control\"]}"))).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        waitDone(json.readTree(body).get("jobId").asText()); // 작업이 끝나기 전에 다음 테스트가 시작되면 그 테스트의 준비된 AI 답을 가로챈다(대본이 비어 곧 FAILED 로 끝난다)
    }

    @Test
    @DisplayName("저장한 과제를 TaskDefRepository 로 다시 읽으면 Draft 와 같다 (숨은 테스트는 test/ 를 뗀 경로)")
    void roundTrip() {
        DevDraftDto d = good("flow-roundtrip");
        ai.script.add(d);
        generate();

        TaskDefDto def = tasks.get("flow-roundtrip");
        assertThat(def.type()).isEqualTo("dev");
        assertThat(def.title()).isEqualTo(d.title());
        assertThat(def.minutes()).isEqualTo(60);
        assertThat(def.description()).containsExactlyElementsOf(d.description());
        assertThat(def.requirements()).containsExactlyElementsOf(d.requirements());
        assertThat(def.followUps()).containsExactly(GeneratedTaskRepository.DEV_FOLLOW_UPS.get(0),
                GeneratedTaskRepository.DEV_FOLLOW_UPS.get(1), d.taskFollowUp());
        assertThat(def.openFile()).isEqualTo("test/shop/CartTest.java");
        assertThat(def.d4Minutes()).containsExactly(20, 30, 40, 50);

        assertThat(tasks.visibleFiles("flow-roundtrip")).containsOnlyKeys("src/shop/Cart.java", "test/shop/CartTest.java", "NOTES.md")
                .containsEntry("src/shop/Cart.java", d.files().getFirst().content());
        assertThat(tasks.hiddenFiles("flow-roundtrip")).containsOnlyKeys("shop/HiddenCartTest.java", "answer.md",
                "_gen/report.json", "_gen/solution/src/shop/Cart.java.txt",
                "_gen/wrong-fixes/1/reason.md", "_gen/wrong-fixes/1/src/shop/Cart.java.txt",
                "_gen/wrong-fixes/2/reason.md", "_gen/wrong-fixes/2/src/shop/Cart.java.txt",
                "_gen/alt-solutions/1/note.md", "_gen/alt-solutions/1/src/shop/Cart.java.txt")
                .containsEntry("shop/HiddenCartTest.java", d.hiddenTests().getFirst().content())
                .containsEntry("answer.md", d.answer())
                .containsEntry("_gen/solution/src/shop/Cart.java.txt", d.solution().getFirst().content());
    }

    @Test
    @DisplayName("같은 code 로 또 만들면 -2, -3 이 붙는다")
    void duplicateCode() {
        ai.script.add(good("flow-dup"));
        ai.script.add(good("Flow Dup"));
        ai.script.add(good("flow-dup"));
        assertThat(generate().taskCode()).isEqualTo("flow-dup");
        assertThat(generate().taskCode()).isEqualTo("flow-dup-2");
        assertThat(generate().taskCode()).isEqualTo("flow-dup-3");
    }

    @Test
    @DisplayName("처음 검사에 실패하면 실패한 검사 이름과 내용을 붙여 1번만 다시 만들고 저장한다")
    void retryOnce() throws Exception {
        ai.script.add(bad("flow-retry-1"));
        ai.script.add(good("flow-retry-2"));
        var o = generate();

        assertThat(o.passed()).isTrue();
        assertThat(o.attempts()).isEqualTo(2);
        assertThat(o.taskCode()).isEqualTo("flow-retry-2");
        assertThat(ai.users).hasSize(2);
        assertThat(ai.users.get(1)).contains(DevCheckService.SOLVED_PASSES).contains("테스트");
        assertThat(ai.users.get(0)).doesNotContain(DevCheckService.SOLVED_PASSES);
        assertThat(steps).containsExactly("생성 중", "확인 중", "다시 생성 중", "확인 중", "AI 단독 풀이 중", "저장 중");
        assertThat(records.findByCode("flow-retry-1")).isEmpty();
        var report = json.readTree(writer.report("flow-retry-2"));
        assertThat(report.get("attempts").asInt()).isEqualTo(2);
        assertThat(report.get("inputTokens").asLong()).isEqualTo(2000);

        var log = report.get("attemptLog");
        assertThat(log).hasSize(2);
        assertThat(log.get(0).get("number").asInt()).isEqualTo(1);
        assertThat(log.get(0).get("passed").asBoolean()).isFalse();
        assertThat(log.get(0).get("problems").get(0).get("name").asText()).isEqualTo(DevCheckService.SOLVED_PASSES);
        assertThat(log.get(0).get("problems").get(0).get("level").asText()).isEqualTo("fail");
        assertThat(log.get(0).get("problems").get(0).get("detail").asText()).contains("테스트");
        assertThat(log.get(0).has("seconds")).isTrue();
        assertThat(log.get(1).get("number").asInt()).isEqualTo(2);
        assertThat(log.get(1).get("passed").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("LIVE 에서 AI 단독 풀이가 풀리면 다시 만들지 않고, 검수용 기록에 AI 의 변경 요약과 단서 문장(메모의 해법 문장)을 남긴다")
    void soloRecordHasChangeSummaryAndClues() {
        String clueNotes = TaskGenFixtures.NOTES + "- 쿠폰은 한 장만 적용하도록 고치면 됩니다.\n";
        DevDraftDto clued = TaskGenFixtures.edit(good("flow-clue-1"), b -> b.files(List.of(
                TaskGenFixtures.f("src/shop/Cart.java", TaskGenFixtures.CART_START),
                TaskGenFixtures.f("test/shop/CartTest.java", "package shop;\nclass CartTest {}\n"),
                TaskGenFixtures.f("NOTES.md", clueNotes))));
        ai.script.add(clued);
        ai.script.add(good("flow-clue-never"));
        ai.soloScript.add(soloAnswer(TaskGenFixtures.CART_SOLVED));
        var o = generator.generate(new com.pair.domain.taskgen.dto.TaskGenRequest("DEV", "쿠폰 할인 계산", "쿠폰 두 장을 겹치면 할인이 중복 적용", "LIVE", 60),
                1L, s -> steps.add(s.text()));

        assertThat(o.attempts()).isEqualTo(1);
        assertThat(o.passed()).isTrue();
        String detail = o.checks().stream().filter(c -> c.name().equals(SoloSolveService.NAME)).findFirst().orElseThrow().detail();
        assertThat(detail).contains("AI 가 바로 고친 곳").contains("sum += 11;");
        assertThat(detail).contains("[NOTES.md] 쿠폰은 한 장만 적용하도록 고치면 됩니다");
        assertThat(detail).doesNotContain("다시 설계 지시").doesNotContain("[NOTES.md] 고객 A");
    }

    /** 정답 변경이 33줄이라(60분 실패선 28줄 이상, 목표 35줄 미만) 분량 경고(warn)만 나오는 Draft */
    private static DevDraftDto small(String code) {
        String solved = TaskGenFixtures.CART_SOLVED.replace("sum += 44;", "").replace("sum += 43;", "").replace("sum += 42;", "")
                .replace("sum += 41;", "").replace("sum += 40;", "");
        return TaskGenFixtures.edit(TaskGenFixtures.withSolution(TaskGenFixtures.good(), solved), b -> b.code(code));
    }

    @Test
    @DisplayName("fail 검사에 걸리면 이름과 내용을 붙여 1번 다시 만들고, 다시 만든 것이 통과하면 그것을 저장한다")
    void failLevelRegenerates() throws Exception {
        ai.script.add(bad("flow-leak-1"));
        ai.script.add(good("flow-leak-2"));
        var o = generate();

        assertThat(o.passed()).isTrue();
        assertThat(o.attempts()).isEqualTo(2);
        assertThat(ai.users).hasSize(2);
        assertThat(ai.users.get(1)).contains(DevCheckService.SOLVED_PASSES);
        assertThat(records.findByCode("flow-leak-1")).isEmpty();
        assertThat(json.readTree(writer.report("flow-leak-2")).get("checks")).allSatisfy(c -> assertThat(c.get("ok").asBoolean()).isTrue());
    }

    @Test
    @DisplayName("warn 만 있으면 다시 만들지 않고 그대로 저장한다. report 에 level 이 남고 passed 는 true")
    void warnOnlyIsSavedAsIs() throws Exception {
        ai.script.add(small("flow-warn"));
        ai.script.add(good("flow-never-2"));
        var o = generate();

        assertThat(o.passed()).isTrue();
        assertThat(o.attempts()).isEqualTo(1);
        assertThat(ai.users).hasSize(1);
        assertThat(steps).containsExactly("생성 중", "확인 중", "AI 단독 풀이 중", "저장 중");
        assertThat(o.checks()).filteredOn(c -> !c.ok()).extracting(GenCheckResultDto::name).containsExactly(DevCheckService.AMOUNT);
        assertThat(records.findByCode("flow-warn").orElseThrow().getStatus()).isEqualTo(Task.Status.HIDDEN);

        var report = json.readTree(writer.report("flow-warn"));
        assertThat(report.get("passed").asBoolean()).isTrue();
        assertThat(report.get("attempts").asInt()).isEqualTo(1);
        for (var c : report.get("checks")) {
            boolean amount = c.get("name").asText().equals(DevCheckService.AMOUNT);
            boolean solo = c.get("name").asText().equals(SoloSolveService.NAME);
            assertThat(c.get("level").asText()).isEqualTo(amount || solo ? "warn" : "fail");
            assertThat(c.get("ok").asBoolean()).isEqualTo(!amount);
            assertThat(c.has("name") && c.has("detail")).isTrue();
        }
    }

    @Test
    @DisplayName("fail 과 warn 이 함께 있으면 fail 만 다시 만들 때 프롬프트에 붙고, warn 은 붙지 않는다")
    void retryPromptHasOnlyFail() {
        DevDraftDto mixed = small("flow-mix-1");
        ai.script.add(TaskGenFixtures.withSolution(mixed, mixed.solution().getFirst().content().replace(" // FIXED", "")));
        ai.script.add(small("flow-mix-2"));
        var o = generate();

        assertThat(o.attempts()).isEqualTo(2);
        assertThat(o.passed()).isTrue();
        assertThat(ai.users.get(1)).contains(DevCheckService.SOLVED_PASSES).doesNotContain(DevCheckService.AMOUNT);
    }

    @Test
    @DisplayName("두 번 다 실패해도 실패 표시와 함께 저장한다 (AI 는 2번까지만 부른다)")
    void failTwiceStillSaved() throws Exception {
        ai.script.add(bad("flow-fail-1"));
        ai.script.add(bad("flow-fail-2"));
        ai.script.add(good("flow-never"));
        var o = generate();

        assertThat(o.passed()).isFalse();
        assertThat(o.attempts()).isEqualTo(2);
        assertThat(ai.users).hasSize(2);
        assertThat(o.checks()).filteredOn(c -> !c.ok()).extracting(GenCheckResultDto::name).containsExactly(DevCheckService.SOLVED_PASSES);
        assertThat(records.findByCode("flow-fail-2").orElseThrow().getStatus()).isEqualTo(Task.Status.HIDDEN);
        var report = json.readTree(writer.report("flow-fail-2"));
        assertThat(report.get("passed").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("다시 만들기 호출이 AI 오류로 실패하면 첫 결과를 실패 표시와 함께 저장한다")
    void retryAiError() throws Exception {
        ai.script.add(bad("flow-retry-err"));
        ai.script.add(new AiUnavailableException("OpenAI 요청 한도에 걸렸습니다 (429)."));
        var o = generate();

        assertThat(o.passed()).isFalse();
        assertThat(o.attempts()).isEqualTo(1);
        assertThat(json.readTree(writer.report("flow-retry-err")).get("retryError").asText()).contains("429");
    }

    @Test
    @DisplayName("첫 AI 호출이 실패하면 저장하지 않고 예외를 던진다")
    void aiErrorNothingSaved() {
        long before = records.count();
        ai.script.add(new AiUnavailableException("OpenAI API 키가 올바르지 않습니다 (401)."));
        assertThatThrownBy(this::generate).isInstanceOf(AiUnavailableException.class);
        assertThat(records.count()).isEqualTo(before);
    }

    @Test
    @DisplayName("gen-report 는 AI 로 만들지 않은 과제나 없는 과제면 404")
    void reportNotFound() {
        assertThatThrownBy(() -> writer.report("no-such-task")).isInstanceOf(TaskNotFoundException.class);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String role) {
        return b.header(HeaderCurrentUserResolver.USER_ID, 1).header(HeaderCurrentUserResolver.ROLE, role)
                .header(HeaderCurrentUserResolver.COMPANY_ID, 601);
    }

    private static final String FORM = """
            {"track":"DEV","topic":"쿠폰 할인 계산","trap":"쿠폰 중복 적용"}
            """;

    @Test
    @DisplayName("ADMIN 이 아니면 세 API 모두 403")
    void notAdminForbidden() throws Exception {
        for (String role : List.of("USER", "MANAGER")) {
            mvc.perform(as(post("/api/admin/task-gen"), role).contentType(MediaType.APPLICATION_JSON).content(FORM))
                    .andExpect(status().isForbidden());
            mvc.perform(as(get("/api/admin/task-gen/x"), role)).andExpect(status().isForbidden());
            mvc.perform(as(get("/api/admin/tasks/x/gen-report"), role)).andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("폼 검사: 모르는 track, 빈 값·범위 밖은 400")
    void formValidation() throws Exception {
        mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("DEV", "XYZ"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("DEV 또는 BIZ")));
        mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("쿠폰 할인 계산", " "))).andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("}", ",\"minutes\":30}"))).andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("}", ",\"minutes\":90}"))).andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content(FORM.replace("}", ",\"usage\":\"OTHER\"}"))).andExpect(status().isBadRequest());
    }

    private String waitDone(String jobId) throws Exception {
        for (int i = 0; i < 100; i++) {
            String body = mvc.perform(as(get("/api/admin/task-gen/" + jobId), "ADMIN")).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            String st = json.readTree(body).get("status").asText();
            if (!st.equals("RUNNING") && !st.equals("QUEUED")) return body;
            jobSvc.tick();
            Thread.sleep(100);
        }
        throw new AssertionError("작업이 끝나지 않았습니다");
    }

    private String startJob() throws Exception {
        String body = mvc.perform(as(post("/api/admin/task-gen"), "ADMIN").contentType(MediaType.APPLICATION_JSON).content(FORM))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("jobId").asText();
    }

    @Test
    @DisplayName("생성 작업: 202 jobId → 상태 조회로 DONE 과 taskCode → gen-report 조회")
    void jobEndToEnd() throws Exception {
        ai.script.add(good("flow-api"));
        var done = json.readTree(waitDone(startJob()));
        assertThat(done.get("status").asText()).as("작업 응답: %s", done).isEqualTo("DONE");
        assertThat(done.get("taskCode").asText()).isEqualTo("flow-api");
        assertThat(done.get("passed").asBoolean()).isTrue();
        assertThat(done.get("checks")).hasSize(14);

        mvc.perform(as(get("/api/admin/tasks/flow-api/gen-report"), "ADMIN")).andExpect(status().isOk())
                .andExpect(jsonPath("$.attempts").value(1)).andExpect(jsonPath("$.checks.length()").value(14));
        mvc.perform(as(get("/api/admin/tasks/order-deadlock/gen-report"), "ADMIN")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/admin/task-gen/no-such-job"), "ADMIN")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AI 오류면 작업은 FAILED, 과제는 저장되지 않는다")
    void jobFailed() throws Exception {
        long before = records.count();
        ai.script.add(new AiUnavailableException("OpenAI 요청 한도에 걸렸습니다 (429)."));
        var done = json.readTree(waitDone(startJob()));
        assertThat(done.get("status").asText()).isEqualTo("FAILED");
        assertThat(done.get("error").asText()).contains("429");
        assertThat(records.count()).isEqualTo(before);
    }

    @Test
    @DisplayName("동시에 도는 작업이 상한(2)을 넘으면 거절하지 않고 대기열에 둔다(대기 순번 1). 하나가 끝나면 세 번째가 시작한다")
    void concurrencyLimit() throws Exception {
        ai.gate = new CountDownLatch(1);
        ai.script.add(good("flow-limit-1"));
        ai.script.add(good("flow-limit-2"));
        ai.script.add(good("flow-limit-3"));
        String a = startJob();
        String b = startJob();
        String c = startJob();
        // 두 작업이 실제로 RUNNING 이 될 때까지 기다린다(한 번의 tick 으로 집힌다고 가정하지 않는다)
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).pollInterval(java.time.Duration.ofMillis(50)).untilAsserted(() -> {
            jobSvc.tick();
            assertThat(jobSvc.status(a).status()).isEqualTo(TaskGenJobService.State.RUNNING);
            assertThat(jobSvc.status(b).status()).isEqualTo(TaskGenJobService.State.RUNNING);
        });
        assertThat(jobSvc.status(c).status()).isEqualTo(TaskGenJobService.State.QUEUED);
        assertThat(jobSvc.status(c).queuePosition()).isEqualTo(1);

        ai.gate.countDown();
        waitDone(a);
        waitDone(b);
        waitDone(c);
        assertThat(jobSvc.status(c).status()).isEqualTo(TaskGenJobService.State.DONE);
    }

    private static com.pair.domain.taskgen.dto.SoloAnswerDto soloAnswer(String content) {
        return new com.pair.domain.taskgen.dto.SoloAnswerDto(List.of(TaskGenFixtures.f("src/shop/Cart.java", content)));
    }

    @Test
    @DisplayName("fail 검사가 모두 통과하면 참고 지표 AI 단독 풀이를 1번만 돌리고 풀이 파일(_gen/solo)과 토큰을 저장한다. 풀려도 다시 만들지 않는다")
    void soloSolvedIsOnlyRecorded() throws Exception {
        ai.script.add(good("flow-solo"));
        ai.script.add(good("flow-solo-never"));
        ai.soloScript.add(soloAnswer(TaskGenFixtures.CART_SOLVED));
        var o = generate();

        assertThat(o.passed()).isTrue();
        assertThat(o.attempts()).isEqualTo(1);
        assertThat(ai.users).hasSize(1);
        assertThat(ai.soloUsers).hasSize(1);
        assertThat(ai.soloUsers.getFirst()).doesNotContain("HiddenCartTest", "couponOnce", "쿠폰은 한 장만 적용한다", "중복 적용");
        assertThat(o.checks()).filteredOn(c -> c.name().equals(SoloSolveService.NAME)).singleElement().satisfies(c -> {
            assertThat(c.ok()).isTrue();
            assertThat(c.level()).isEqualTo("warn");
            assertThat(c.detail()).contains("숨은 결함을 잡았어요");
        });

        var report = json.readTree(writer.report("flow-solo"));
        assertThat(report.get("passed").asBoolean()).isTrue();
        assertThat(report.get("inputTokens").asLong()).isEqualTo(1000);
        assertThat(report.get("details").get("soloTokens").get("input").asLong()).isEqualTo(30);
        assertThat(report.get("details").get("soloTokens").get("output").asLong()).isEqualTo(20);
        assertThat(tasks.hiddenFiles("flow-solo")).containsKeys("_gen/solo/1/src/shop/Cart.java.txt");
    }

    @Test
    @DisplayName("LIVE 용도도 AI 단독 풀이가 풀리든(잡음) 못 풀든(지나침) 다시 만들지 않고 통과한다")
    void soloNeverRegeneratesForLive() {
        var live = new com.pair.domain.taskgen.dto.TaskGenRequest("DEV", "쿠폰 할인 계산", "쿠폰 두 장을 겹치면 할인이 중복 적용", "LIVE", 60);
        ai.script.add(good("flow-live-1"));
        ai.soloScript.add(soloAnswer(TaskGenFixtures.CART_SOLVED));
        var solved = generator.generate(live, 1L, s -> steps.add(s.text()));
        assertThat(solved.attempts()).isEqualTo(1);
        assertThat(solved.passed()).isTrue();
        assertThat(ai.users).hasSize(1);

        ai.script.add(good("flow-live-2"));
        ai.soloScript.add(soloAnswer(TaskGenFixtures.CART_START));
        var missed = generator.generate(live, 1L, s -> steps.add(s.text()));
        assertThat(missed.attempts()).isEqualTo(1);
        assertThat(missed.passed()).isTrue();
        assertThat(missed.checks()).filteredOn(c -> c.name().equals(SoloSolveService.NAME)).singleElement()
                .satisfies(c -> assertThat(c.detail()).contains("숨은 결함을 지나쳤어요"));
    }

    @Test
    @DisplayName("fail 검사가 있어 다시 만들 때는 첫 Draft 에 AI 단독 풀이를 돌리지 않고 최종 Draft 에만 1번 돌린다")
    void soloOnlyOnFinalDraft() {
        ai.script.add(bad("flow-solo-first"));
        ai.script.add(good("flow-solo-second"));
        ai.soloScript.add(soloAnswer(TaskGenFixtures.CART_START));
        var o = generate();

        assertThat(o.attempts()).isEqualTo(2);
        assertThat(ai.soloUsers).hasSize(1);
        assertThat(o.checks()).filteredOn(c -> c.name().equals(SoloSolveService.NAME)).singleElement()
                .satisfies(c -> assertThat(c.detail()).contains("1번 중 1번 숨은 테스트에서 실패"));
    }

    @Test
    @DisplayName("다시 만들어도 fail 검사가 남으면 AI 단독 풀이는 건너뛴다 (AI 호출 없음)")
    void soloSkippedWhenStillFailing() {
        ai.script.add(bad("flow-solo-bad1"));
        ai.script.add(bad("flow-solo-bad2"));
        var o = generate();

        assertThat(o.passed()).isFalse();
        assertThat(ai.soloUsers).isEmpty();
        assertThat(o.checks()).filteredOn(c -> c.name().equals(SoloSolveService.NAME)).singleElement()
                .satisfies(c -> assertThat(c.detail()).startsWith("건너뜀"));
    }

    @Test
    @DisplayName("E2·E3: 판단 지점의 근거가 자료에 없으면 fail 이라 1회 다시 만들고, 실패 내용이 다시 만들기 프롬프트에 들어간다")
    void judgmentFailRegenerates() {
        var noBasis = new com.pair.domain.taskgen.dto.DevDraftDto.JudgmentPoint("정할 것", List.of("가", "나"), "자료 어디에도 없는 문장입니다 정말로");
        ai.script.add(TaskGenFixtures.edit(good("flow-e2-1"), b -> b.judgmentPoints(List.of(noBasis))));
        ai.script.add(good("flow-e2-2"));
        var o = generate();

        assertThat(o.attempts()).isEqualTo(2);
        assertThat(o.passed()).isTrue();
        assertThat(ai.users.get(1)).contains(DevCheckService.JUDGMENT).contains("근거 문장을 응시자 자료에서 찾지 못했습니다");
    }
}
