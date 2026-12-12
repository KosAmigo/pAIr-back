package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.OutputTranslationDto;
import com.pair.domain.taskgen.entity.TaskGenCall;
import com.pair.domain.taskgen.repository.TaskGenCallRepository;
import com.pair.global.config.TaskGenTranslateProperties;
import com.pair.infra.sandbox.SourceLanguage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 6차 검토 고치기: 같은 경로 파일 중복, 서버가 만드는 C++ 날짜 헤더, 가나다 ID, 번역 호출 저장 */
class DevReview6Test {

    private static CommandListDto dateList(boolean withDateArg) {
        List<Command> commands = withDateArg
                ? List.of(new Command("ADD", Kind.ACTION, List.of(ArgType.STRING, ArgType.STRING, ArgType.DATETIME, ArgType.INT), "add", Output.NONE),
                        new Command("DAY", Kind.QUERY, List.of(ArgType.DATE), "day", Output.INT))
                : List.of(new Command("COUNT", Kind.QUERY, List.of(ArgType.STRING), "countFor", Output.INT));
        return new CommandListDto("ApprovalDesk", "benefit.ApprovalDesk", null, "benefit/approval_desk.h", withDateArg ? "benefit/date.h" : null, null, null, List.of(), commands);
    }

    private static DevDraftDto javaDraft() {
        return new DevDraftDto("t", "s", "c", "기능 구현", List.of("설명"), List.of("요구사항"), "a", List.of(), List.of(), List.of(), "보통",
                List.of(), List.of(), List.of(), "", List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("핵심 호출과 필러 호출이 같은 경로(date.h)를 둘 다 내도 뒤의 것 하나만 남는다")
    void sameLanguageFilesAreDistinctByPath() {
        List<FileDraft> merged = TranslationService.distinctByPath(List.of(
                new FileDraft("src/supplies/date.h", "#pragma once\nstruct Date { int y; int m; int d; };\n"),
                new FileDraft("src/supplies/ledger.h", "#pragma once\n"),
                new FileDraft("src/supplies/date.h", "#pragma once\nstruct Date { int y; int m; int d; };\nstruct DateTime { int y; int m; int d; int h; int min; };\n")));
        assertThat(merged).extracting(FileDraft::path).containsExactly("src/supplies/date.h", "src/supplies/ledger.h");
        assertThat(merged.getFirst().content()).contains("DateTime");
    }

    @Test
    @DisplayName("C++ 날짜 헤더는 서버가 만든다: 모델이 낸 같은 경로 파일은 버리고 Date, DateTime 을 연산자와 함께 정의한다")
    void serverMakesTheCppDateHeader() {
        CommandListDto list = dateList(true);
        // 6차 실패: 모델이 낸 date.h 에 DateTime 이 없거나 두 번 들어 있었다
        List<FileDraft> modelFiles = List.of(
                new FileDraft("src/benefit/approval_desk.h", "#pragma once\nclass ApprovalDesk { void add(const std::string& a, const std::string& b, DateTime at, long long n); };\n"),
                new FileDraft("src/benefit/approval.h", "#pragma once\nstruct Approval { DateTime at; };\n"),
                new FileDraft("src/benefit/date.h", "#pragma once\nstruct Date { int y; int m; int d; };\n"),
                new FileDraft("src/benefit/date.h", "#pragma once\nstruct Date { int y; int m; int d; };\n"));
        OutputTranslationDto t = new OutputTranslationDto(modelFiles, List.of());
        DevDraftDto out = TranslationService.assembleOutput(javaDraft(), t, SourceLanguage.CPP, list, new OutputMainService());
        List<String> paths = out.files().stream().map(FileDraft::path).toList();
        assertThat(paths).doesNotHaveDuplicates();
        assertThat(paths.stream().filter("src/benefit/date.h"::equals)).hasSize(1);
        String header = out.files().stream().filter(f -> f.path().equals("src/benefit/date.h")).findFirst().orElseThrow().content();
        assertThat(header).contains("struct Date", "struct DateTime", "operator==", "operator<=>", "int min;");
        // DateTime 을 쓰는 비날짜 헤더에는 include 가 들어간다
        String approval = out.files().stream().filter(f -> f.path().equals("src/benefit/approval.h")).findFirst().orElseThrow().content();
        assertThat(approval).contains("#include \"benefit/date.h\"");
    }

    @Test
    @DisplayName("날짜 인자가 없는 과제에는 날짜 헤더를 넣지 않는다")
    void noDateHeaderWithoutDateArguments() {
        CommandListDto list = dateList(false);
        OutputTranslationDto t = new OutputTranslationDto(List.of(new FileDraft("src/benefit/approval_desk.h", "#pragma once\nclass ApprovalDesk {};\n")), List.of());
        DevDraftDto out = TranslationService.assembleOutput(javaDraft(), t, SourceLanguage.CPP, list, new OutputMainService());
        assertThat(out.files()).extracting(FileDraft::path).noneMatch(p -> p.endsWith("date.h"));
        List<List<FileDraft>> kept = CppNameService.withServerDateHeader(List.of(new FileDraft("src/benefit/date.h", "x")), List.of(), list);
        assertThat(kept.getFirst()).hasSize(1); // 날짜 헤더 경로가 없으면(null) 손대지 않는다
    }

    @Test
    @DisplayName("사용자가 정한 날짜 타입 이름을 따른다")
    void dateHeaderUsesTheListedTypeNames() {
        CommandListDto list = new CommandListDto("A", "a.A", null, null, "a/date.h", "CalDate", "CalTime", List.of(),
                List.of(new Command("D", Kind.QUERY, List.of(ArgType.DATE), "d", Output.INT)));
        String src = CppNameService.dateHeaderSource(list);
        assertThat(src).contains("struct CalDate", "struct CalTime").doesNotContain("struct Date ");
    }

    @Test
    @DisplayName("번역 프롬프트는 날짜 헤더를 만들지 말라고 한다")
    void promptTellsNotToMakeTheDateHeader() throws Exception {
        var f = TranslationService.class.getDeclaredField("CPP_OUTPUT_RULES");
        f.setAccessible(true);
        String rules = (String) f.get(null);
        assertThat(rules).contains("서버가 만들어 넣으므로 만들지 않습니다").doesNotContain("[Main 이 부르는 모양]의 경로에 만들어 files 에 넣습니다");
    }

    // ---- 가나다 ID ----

    private static OutputCaseDto input(String name, String text) {
        return new OutputCaseDto(name, "", false, "", text, null);
    }

    @Test
    @DisplayName("매개변수 이름이 ID 같지 않아도 값이 가나다 차례 이름이면 코드가 번호 꼴로 바꾼다(부서가, 부서나)")
    void sequencedNamesInAnyStringArgumentAreFilled() {
        CommandListDto list = new CommandListDto("MailingLedger", "mailing.MailingLedger", null, null, null, null, null, List.of(),
                List.of(new Command("ADD", Kind.ACTION, List.of(ArgType.STRING, ArgType.INT), "addRow", Output.NONE),
                        new Command("TOTAL", Kind.QUERY, List.of(ArgType.STRING), "totalFor", Output.INT)));
        List<String> api = List.of("추가: MailingLedger.addRow(String department, long amount): void", "추가: MailingLedger.totalFor(String department): long");
        List<OutputCaseDto> cases = List.of(input("required_1", "ADD 부서가 1000\nADD 부서나 2000\nADD 부서가 500\nTOTAL 부서가"), input("required_2", "ADD 부서다 10\nTOTAL 부서다"));
        List<OutputCaseDto> out = OutputIdService.filled(list, api, cases);
        for (OutputCaseDto c : out) assertThat(OutputQualityService.badIdsInInput(c.input())).isEmpty();
        String[] lines = out.getFirst().input().split("\n");
        assertThat(lines[0]).matches("ADD [A-Z]{1,3}-\\d{4} 1000");
        assertThat(lines[0].split(" ")[1]).isEqualTo(lines[2].split(" ")[1]).isEqualTo(lines[3].split(" ")[1]).isNotEqualTo(lines[1].split(" ")[1]);
    }

    @Test
    @DisplayName("설계도 직후 검사: 설계도 글에 가나다 차례 이름이 있으면 설계도 단계 문제로 알린다(깨끗하면 없음)")
    void blueprintWithSequencedNamesIsAProblem() {
        DevOutputBlueprintDto bad = blueprint("부서가 요청한 우편물과 부서나 반대한 우편물을 월별로 센다. 부서다는 제외한다.");
        List<String> problems = DevOutputRunService.sequencedIdProblems(bad);
        assertThat(problems).hasSize(1);
        assertThat(problems.getFirst()).contains("부서가", "부서나", "R-1042");
        assertThat(DevOutputRunService.sequencedIdProblems(blueprint("DPT-1042 부서의 우편물을 월별로 센다. 영업팀은 제외한다."))).isEmpty();
    }

    private static DevOutputBlueprintDto blueprint(String scenario) {
        return new DevOutputBlueprintDto("t", "s", "c", "기능 구현", List.of(), scenario, List.of(), List.<BlueprintDto.Fact>of(), List.of(), List.of(), List.of(), null, List.of(),
                List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("프롬프트는 나쁜 ID 이름(접수가, 회원칠, 가나다)을 예로 적지 않는다")
    void promptsDoNotQuoteBadIdNames() throws Exception {
        java.nio.file.Path src = java.nio.file.Path.of("src/main/java/com/pair/domain/taskgen/service/OutputPromptService.java");
        String text = java.nio.file.Files.readString(src);
        assertThat(text).doesNotContain("접수가", "회원칠", "가나다", "수리기칠");
    }

    // ---- 번역 호출 저장 ----

    @Test
    @DisplayName("번역 호출은 생성 작업 안에서 task_gen_calls 에 저장되고, 같은 입력으로 다시 돌면 저장된 결과를 쓴다")
    void translationCallsAreSavedAndReused() {
        TaskGenCallRepository repo = mock(TaskGenCallRepository.class);
        TaskGenAiService ai = mock(TaskGenAiService.class);
        var cfg = new TaskGenTranslateProperties("claude-sonnet-5-5", "medium", 48000, 2, true);
        OutputTranslationDto answer = new OutputTranslationDto(List.of(new FileDraft("src/a/x.py", "x = 1\n")), List.of());
        when(ai.generate(anyString(), anyString(), anyString(), eq(OutputTranslationDto.class), anyInt(), anyString())).thenReturn(new TaskGenAiService.Output<>(answer, 100, 50));
        TranslationService service = new TranslationService(ai, cfg);

        JobCallService job = new JobCallService("job-1", repo, new ObjectMapper());
        job.bind();
        try {
            var first = service.call(SourceLanguage.PYTHON, "system", "user", OutputTranslationDto.class);
            assertThat(first.value()).isEqualTo(answer);
            verify(repo, times(1)).save(any(TaskGenCall.class));
        } finally {
            JobCallService.unbind();
        }

        // 이어 하기: 같은 작업이 같은 입력을 다시 부르면 저장된 결과를 쓰고 모델을 부르지 않는다
        String hash = JobCallService.hash(cfg.model(), cfg.effort(), cfg.maxTokens(), "system", "user", OutputTranslationDto.class.getName());
        TaskGenCall stored = new TaskGenCall("c-1", "job-1", hash, 0, TranslationService.CALL_STAGE, "PYTHON", "anthropic", "{\"files\":[{\"path\":\"src/a/x.py\",\"content\":\"x = 1\\n\"}],\"solution\":[]}", 100, 50, Instant.now());
        when(repo.findByJobIdAndInputHashAndNth("job-1", hash, 0)).thenReturn(Optional.of(stored));
        JobCallService resumed = new JobCallService("job-1", repo, new ObjectMapper());
        resumed.bind();
        try {
            var again = service.call(SourceLanguage.PYTHON, "system", "user", OutputTranslationDto.class);
            assertThat(again.value().files()).extracting(FileDraft::path).containsExactly("src/a/x.py");
            assertThat(again.inputTokens()).isEqualTo(100);
            assertThat(resumed.reusedCount()).isEqualTo(1);
            verify(ai, times(1)).generate(anyString(), anyString(), anyString(), eq(OutputTranslationDto.class), anyInt(), anyString());
        } finally {
            JobCallService.unbind();
        }
    }

    @Test
    @DisplayName("취소된 작업에서는 번역 모델 호출을 더 보내지 않는다")
    void canceledJobSendsNoTranslationCall() {
        TaskGenCallRepository repo = mock(TaskGenCallRepository.class);
        TaskGenAiService ai = mock(TaskGenAiService.class);
        var cfg = new TaskGenTranslateProperties("claude-sonnet-5-5", "medium", 48000, 2, true);
        TranslationService service = new TranslationService(ai, cfg);
        JobCallService job = new JobCallService("job-c", repo, new ObjectMapper());
        job.canceledWhen(() -> true);
        job.bind();
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.call(SourceLanguage.PYTHON, "s", "u", OutputTranslationDto.class))
                    .isInstanceOf(com.pair.domain.taskgen.exception.JobCanceledException.class);
        } finally {
            JobCallService.unbind();
        }
        verify(ai, never()).generate(anyString(), anyString(), anyString(), eq(OutputTranslationDto.class), anyInt(), anyString());
    }

    @Test
    @DisplayName("생성 작업 밖에서는 저장하지 않고 그냥 부른다")
    void outsideAJobNothingIsSaved() {
        TaskGenCallRepository repo = mock(TaskGenCallRepository.class);
        TaskGenAiService ai = mock(TaskGenAiService.class);
        var cfg = new TaskGenTranslateProperties("claude-sonnet-5-5", "medium", 48000, 2, true);
        when(ai.generate(anyString(), anyString(), anyString(), eq(OutputTranslationDto.class), anyInt(), anyString()))
                .thenReturn(new TaskGenAiService.Output<>(new OutputTranslationDto(List.of(), List.of()), 1, 1));
        new TranslationService(ai, cfg).call(SourceLanguage.CPP, "s", "u", OutputTranslationDto.class);
        verify(repo, never()).save(any());
    }
}
