package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.dto.TicketDto;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.domain.taskgen.service.TaskPipelineServiceTest.StageAi;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 출력 비교형 과제 저장: 보이는 파일·읽기 전용·숨김 표시가 규칙(샌드박스_서버_운영.md 4.1)대로이고, 복원하면 같은 Draft 가 된다. 모델·실행은 가짜 */
class OutputTaskSaveTest extends ExamIntegrationTest {

    @Autowired GeneratedTaskRepository writer;
    @Autowired TaskRepository tasks;
    @Autowired TaskFileRepository files;
    @Autowired DevDraftRestoreService restore;

    private static DevDraftDto draft(String code) {
        StageAi ai = new StageAi().add(DevOutputBlueprintDto.class, OutputTaskFixtures.blueprint()).add(DevWritingDto.class, OutputTaskFixtures.writing())
                .add(DevCodeDto.class, OutputTaskFixtures.code()).add(DevOutputAnswerDto.class, OutputTaskFixtures.answer())
                .add(CaseInputDto.class, OutputTaskFixtures.caseInputs(Map.of()));
        DevDraftDto d = new DevPipelineService(ai, new TaskGenProperties(null, null, null, null, null), true, new OutputTaskFixtures.FakeRunner(), new OutputMainService())
                .start(OutputTaskFixtures.FORM).create(s -> {});
        return new DevDraftDto(d.title(), d.summary(), code, d.category(), d.description(), d.requirements(), d.answer(), List.of(), d.hiddenTests(), d.solution(),
                d.difficulty(), d.competencies(), d.trapKeywords(), d.wrongFixes(), d.taskFollowUp(), d.altSolutions(), d.judgmentPoints(), d.hiddenFlaws())
                .withOutput(d.commandList(), d.cases(), d.files(), d.hiddenTests()).withTicket(d.ticket());
    }

    @Autowired TaskDefRepository defs;

    @Test
    void savesTicketInSettingsAndCopiesItToLanguageVariants() {
        DevDraftDto d = draft("out-ticket");
        assertThat(d.ticket()).isNotNull();
        String code = save(d);
        String settings = tasks.findByCode(code).orElseThrow().getSettings();
        assertThat(settings).contains("\"ticket\"", "\"key\":\"PAIR-", "\"status\":\"진행 중\"", "\"assignee\":\"나\"", "\"due\":\"오늘\"", "박민호(운영지원팀)");

        // 응시자·콘솔이 읽는 과제 정의에 ticket 이 실린다
        TicketDto def = defs.get(code).ticket();
        assertThat(def).isEqualTo(d.ticket());
        assertThat(def.background()).isEqualTo(d.description());
        assertThat(def.links()).isSorted();

        // 언어판은 기준 과제의 ticket 을 그대로 이어받는다
        var py = new LanguageVariantDto("PYTHON", true, 1, d, List.of(), List.of());
        String variantCode = writer.saveVariantsFor(code, OutputTaskFixtures.FORM, List.of(py), 1L, Map.of()).getFirst();
        assertThat(defs.get(variantCode).ticket()).isEqualTo(def);
    }

    private String save(DevDraftDto d) {
        // 생성기가 report details 에 남기는 값(명령 목록·사례 계획 포함)을 그대로 쓴다
        var generator = new DevTaskGeneratorService(null, new TaskGenProperties(null, null, null, null, null), new OutputTaskFixtures.FakeRunner(), writer, null);
        var form = OutputTaskFixtures.FORM.withCompetencies(d.competencies()); // 생성기처럼 모델이 고른 역량을 폼에 담아 저장한다
        var report = new TaskGeneratorService.GenReport("test", 1, 0, 0, 0, true, form, List.of(), null, generator.details(d));
        return writer.saveDev(form, d, report, 1L);
    }

    private List<TaskFile> rows(String code) {
        return files.findByTaskId(tasks.findByCode(code).orElseThrow().getId());
    }

    private static TaskFile row(List<TaskFile> rows, String path) {
        return rows.stream().filter(f -> f.getPath().equals(path)).findFirst().orElseThrow(() -> new AssertionError("없는 파일: " + path));
    }

    @Test
    void savesVisibleReadOnlyAndHiddenFiles() {
        String code = save(draft("out-save"));
        List<TaskFile> rows = rows(code);

        assertThat(row(rows, "src/order/OrderCheckout.java").getVisibility()).isEqualTo(TaskFile.VISIBLE);
        assertThat(row(rows, "src/order/OrderCheckout.java").isReadOnly()).isFalse();
        assertThat(row(rows, "src/Main.java").isReadOnly()).isTrue();
        assertThat(row(rows, "cases/sample_1.in").isReadOnly()).isTrue();
        assertThat(row(rows, "cases/sample_1.out").getVisibility()).isEqualTo(TaskFile.VISIBLE);
        assertThat(row(rows, "cases/my_1.in").isReadOnly()).isFalse();
        assertThat(row(rows, "cases/my_1.in").getContent()).isEmpty();
        assertThat(rows.stream().map(TaskFile::getPath)).doesNotContain("NOTES.md");
        // 업무 자료(이슈, 회의록, 정책 문서)는 응시자가 보되 고치지 못한다
        for (String p : List.of("issues/ISSUE-142.md", "docs/meeting-0612.md", "docs/reward-policy-2025.md")) {
            assertThat(row(rows, p).isReadOnly()).isTrue();
            assertThat(row(rows, p).getVisibility()).isEqualTo(TaskFile.VISIBLE);
        }
        assertThat(row(rows, "cases/required_1.in").getVisibility()).isEqualTo(TaskFile.HIDDEN);
        assertThat(row(rows, "cases/required_1.out").getContent()).isEqualTo("230\n");
        assertThat(row(rows, "cases/optional_1.out").getVisibility()).isEqualTo(TaskFile.HIDDEN);
        assertThat(rows).extracting(TaskFile::getPath).noneMatch(p -> p.startsWith("test/") || p.startsWith("order/"));
        assertThat(rows.stream().filter(f -> f.getPath().startsWith("cases/") && TaskFile.HIDDEN.equals(f.getVisibility()))).hasSize(12);
        assertThat(row(rows, GeneratedTaskRepository.SOLUTION_DIR + "src/order/RewardPolicy.java.txt").getVisibility()).isEqualTo(TaskFile.HIDDEN);
        assertThat(row(rows, "answer.md").getVisibility()).isEqualTo(TaskFile.HIDDEN);
        // 사례 파일 이름은 번호만, 무엇을 보는지(계획)는 숨김 _gen/cases.json 에만
        TaskFile plans = row(rows, GeneratedTaskRepository.CASES_PATH);
        assertThat(plans.getVisibility()).isEqualTo(TaskFile.HIDDEN);
        assertThat(plans.getContent()).contains("\"name\":\"required_1\"", "\"targetsFlaw\":true").doesNotContain("\"input\":\"");
    }

    @Test
    void restoredDraftEqualsSaved() {
        DevDraftDto base = draft("out-roundtrip");
        var labeled = base.cases().stream().map(c -> new com.pair.domain.taskgen.dto.OutputCaseDto(c.name(), c.target(), c.targetsFlaw(), c.basis(), c.input(),
                c.expected(), "계획-" + c.name())).toList();
        DevDraftDto d = base.withOutputFields(base.commandList(), labeled);
        String code = save(d);

        DevDraftDto back = restore.restore(code).draft();

        assertThat(back.outputTask()).isTrue();
        assertThat(back.commandList()).isEqualTo(d.commandList());
        assertThat(back.cases()).isEqualTo(d.cases());
        assertThat(back).usingRecursiveComparison().isEqualTo(d);
    }
}
