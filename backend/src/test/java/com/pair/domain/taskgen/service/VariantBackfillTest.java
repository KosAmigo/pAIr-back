package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.domain.taskgen.service.LanguageVariantFixtures.FakeRunner;
import com.pair.domain.taskgen.service.LanguageVariantFixtures.FakeTranslator;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.config.TaskGenTranslateProperties;
import com.pair.global.error.ConflictException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 저장된 과제 복원(저장의 역연산)과 언어판 나중에 붙이기. 모델·실행은 가짜 */
class VariantBackfillTest extends ExamIntegrationTest {

    @Autowired GeneratedTaskRepository writer;
    @Autowired TaskRepository tasks;
    @Autowired TaskFileRepository files;
    @Autowired DevDraftRestoreService restore;
    @Autowired ObjectMapper json;

    private final FakeRunner runner = new FakeRunner();

    private static DevDraftDto withCode(DevDraftDto d, String code) {
        return new DevDraftDto(d.title(), d.summary(), code, d.category(), d.description(), d.requirements(), d.answer(), d.files(),
                d.hiddenTests(), d.solution(), d.difficulty(), d.competencies(), d.trapKeywords(), d.wrongFixes(), d.taskFollowUp(),
                d.altSolutions(), d.judgmentPoints(), d.hiddenFlaws());
    }

    private String saveBase(String code) {
        DevDraftDto d = withCode(LanguageVariantFixtures.java(), code);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("trapKeywords", d.trapKeywords());
        details.put("taskFollowUp", d.taskFollowUp());
        details.put("judgmentPoints", d.judgmentPoints());
        details.put("hiddenFlaws", d.hiddenFlaws());
        var report = new TaskGeneratorService.GenReport("test", 1, 0, 0, 0, true, LanguageVariantFixtures.form(), List.of(), null, details);
        return writer.saveDev(LanguageVariantFixtures.form(), d, report, 1L, Map.of("1/src/shop/Price.java", "solo"));
    }

    private VariantBackfillService backfill(FakeTranslator ai, int retries, boolean multiLanguage) {
        TaskGenTranslateProperties cfg = new TaskGenTranslateProperties("test-model", "low", 2000, retries, false);
        TaskGenRunService run = multiLanguage ? new TaskGenRunService(runner, runner, 2) : new TaskGenRunService(runner, 2);
        var variants = new LanguageVariantService(new TranslationService(ai, cfg), run, cfg);
        return new VariantBackfillService(restore, variants, writer, tasks);
    }

    private static FakeTranslator goodAi() {
        return new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());
    }

    private static void await(VariantBackfillService s) throws Exception {
        for (int i = 0; i < 200 && s.progress().running(); i++) Thread.sleep(50);
        assertThat(s.progress().running()).isFalse();
    }

    private VariantBackfillService.Item item(VariantBackfillService s, String code) {
        return s.progress().items().stream().filter(i -> i.code().equals(code)).findFirst().orElseThrow();
    }

    @Test
    void restoredDraftEqualsTheSavedOne() {
        String code = saveBase("bf-roundtrip");

        DevDraftRestoreService.Restored r = restore.restore(code);

        assertThat(r.draft()).isEqualTo(withCode(LanguageVariantFixtures.java(), "bf-roundtrip"));
        assertThat(r.form()).isEqualTo(LanguageVariantFixtures.form());
    }

    @Test
    void restoresWrongFixesInSavedOrderBeyondNine() {
        List<DevDraftDto.WrongFix> many = new java.util.ArrayList<>();
        for (int i = 1; i <= 11; i++) many.add(new DevDraftDto.WrongFix("이유 " + i, List.of(new DevDraftDto.FileDraft("src/shop/Price.java", "// w" + i))));
        DevDraftDto base = LanguageVariantFixtures.java();
        DevDraftDto d = new DevDraftDto(base.title(), base.summary(), "bf-many", base.category(), base.description(), base.requirements(), base.answer(),
                base.files(), base.hiddenTests(), base.solution(), base.difficulty(), base.competencies(), base.trapKeywords(), many,
                base.taskFollowUp(), base.altSolutions(), base.judgmentPoints(), base.hiddenFlaws());
        var report = new TaskGeneratorService.GenReport("test", 1, 0, 0, 0, true, LanguageVariantFixtures.form(), List.of(), null,
                Map.of("trapKeywords", d.trapKeywords(), "taskFollowUp", d.taskFollowUp(), "judgmentPoints", d.judgmentPoints(), "hiddenFlaws", d.hiddenFlaws()));
        String code = writer.saveDev(LanguageVariantFixtures.form(), d, report, 1L);

        assertThat(restore.restore(code).draft().wrongFixes()).isEqualTo(many);
    }

    @Test
    void attachesBothLanguagesFollowingBaseStatus() throws Exception {
        String code = saveBase("bf-open");
        Task base = tasks.findByCode(code).orElseThrow();
        base.changeStatus(Task.Status.OPEN, java.time.Instant.now());
        tasks.save(base);
        var s = backfill(goodAi(), 0, true);

        s.start(List.of(code), 12L);
        await(s);

        assertThat(item(s, code).state()).as(String.valueOf(item(s, code).reason())).isEqualTo(VariantBackfillService.State.SUCCEEDED);
        assertThat(item(s, code).saved()).containsExactly(code + "-py", code + "-cpp");
        for (String vc : item(s, code).saved()) {
            Task v = tasks.findByCode(vc).orElseThrow();
            assertThat(v.getBaseTaskId()).isEqualTo(base.getId());
            assertThat(v.getStatus()).isEqualTo(Task.Status.OPEN);
            assertThat(v.getParentTaskId()).isNull();
            JsonNode report = json.readTree(writer.report(vc));
            assertThat(report.path("status").asText()).isEqualTo("saved");
            assertThat(report.path("backfill").asBoolean()).isTrue();
            assertThat(report.path("inputTokens").asLong()).isEqualTo(20);
        }
    }

    @Test
    void skipsTaskThatAlreadyHasVariants() throws Exception {
        String code = saveBase("bf-skip");
        var s = backfill(goodAi(), 0, true);
        s.start(List.of(code), 12L);
        await(s);
        long before = tasks.findAll().size();

        s.start(List.of(code, "bf-skip-py"), 12L);
        await(s);

        assertThat(item(s, code).state()).isEqualTo(VariantBackfillService.State.SKIPPED);
        assertThat(item(s, code).reason()).contains("이미 언어판");
        assertThat(item(s, "bf-skip-py").state()).isEqualTo(VariantBackfillService.State.SKIPPED);
        assertThat(tasks.findAll()).hasSize((int) before);
    }

    @Test
    void savesNothingWhenOneLanguageFails() throws Exception {
        String code = saveBase("bf-fail");
        var brokenCpp = new com.pair.domain.taskgen.dto.TranslationDto(LanguageVariantFixtures.cpp().files(),
                List.of(new DevDraftDto.FileDraft("test/shop/hidden_price_test.cpp", LanguageVariantFixtures.CPP_HIDDEN.replace("total(100, 20), 120", "total(100, 20), 121"))),
                LanguageVariantFixtures.cpp().solution(), LanguageVariantFixtures.cpp().altSolutions(), LanguageVariantFixtures.cpp().wrongFixes());
        var s = backfill(new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", brokenCpp), 0, true);
        long before = tasks.findAll().size();

        s.start(List.of(code, "bf-nothing-here"), 12L);
        await(s);

        assertThat(item(s, code).state()).isEqualTo(VariantBackfillService.State.FAILED);
        assertThat(item(s, code).reason()).contains("CPP");
        assertThat(tasks.findByCode(code + "-py")).as("통과한 Python 도 저장하지 않는다").isEmpty();
        assertThat(tasks.findByCode(code + "-cpp")).isEmpty();
        assertThat(tasks.findAll()).hasSize((int) before);
        assertThat(item(s, "bf-nothing-here").state()).isEqualTo(VariantBackfillService.State.FAILED);
    }

    @Test
    void rejectsLocalModeEmptyListAndConcurrentStart() throws Exception {
        TaskGenTranslateProperties strict = new TaskGenTranslateProperties("test-model", "low", 2000, 0, true);
        var localMode = new VariantBackfillService(restore, new LanguageVariantService(new TranslationService(goodAi(), strict),
                new TaskGenRunService(runner, 2), strict), writer, tasks);
        assertThatThrownBy(() -> localMode.start(List.of("x"), 1L)).isInstanceOf(com.pair.global.error.BadRequestException.class).hasMessageContaining("docker");
        assertThatThrownBy(() -> backfill(goodAi(), 0, true).start(List.of(), 1L)).isInstanceOf(com.pair.global.error.BadRequestException.class);

        String code = saveBase("bf-busy");
        CountDownLatch release = new CountDownLatch(1);
        FakeTranslator inner = goodAi();
        TaskGenAiService blocking = new TaskGenAiService() {
            @Override
            public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return inner.generate(model, system, user, type);
            }
        };
        var busy = new VariantBackfillService(restore, new LanguageVariantService(new TranslationService(blocking,
                new TaskGenTranslateProperties("test-model", "low", 2000, 0, false)), new TaskGenRunService(runner, runner, 2),
                new TaskGenTranslateProperties("test-model", "low", 2000, 0, false)), writer, tasks);
        busy.start(List.of(code), 1L);
        try {
            assertThat(busy.progress().running()).isTrue();
            assertThatThrownBy(() -> busy.start(List.of(code), 1L)).isInstanceOf(ConflictException.class);
        } finally {
            release.countDown();
        }
        await(busy);
        assertThat(item(busy, code).state()).isEqualTo(VariantBackfillService.State.SUCCEEDED);
    }
}
