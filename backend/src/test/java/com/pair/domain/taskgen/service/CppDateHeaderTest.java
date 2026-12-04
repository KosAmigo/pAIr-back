package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.OutputTranslationDto;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** C++ 번역 실패(12-04 7차): 명령 인자에 날짜가 없는데 클래스가 날짜를 써서 date.h 가 없던 문제, 재번역에 주는 컴파일 오류 */
class CppDateHeaderTest {

    private static CommandListDto noDateArgs() {
        return new CommandListDto("PackingDesk", "delivery.PackingDesk", null, "delivery/packing_desk.h", null, null, null, List.of(),
                List.of(new Command("COUNT", Kind.QUERY, List.of(ArgType.STRING), "countFor", Output.INT)));
    }

    private static DevDraftDto javaWith(String code) {
        return new DevDraftDto("t", "s", "c", "기능 구현", List.of("설명"), List.of("요구사항"), "a",
                List.of(new FileDraft("src/delivery/PackingStockReport.java", code)), List.of(), List.of(), "보통",
                List.of(), List.of(), List.of(), "", List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("명령 인자에 날짜가 없어도 Java 클래스가 LocalDate 를 쓰면 패키지 폴더의 date.h 로 정한다")
    void javaDatesGiveTheHeaderPath() {
        CommandListDto out = TranslationService.withDateHeaderForJavaDates(noDateArgs(), javaWith("import java.time.LocalDate;\nclass A { LocalDate d; }\n"));
        assertThat(out.cppDateHeader()).isEqualTo("delivery/date.h");
    }

    @Test
    @DisplayName("날짜를 안 쓰는 Java 면 헤더 경로를 정하지 않는다")
    void noJavaDatesNoHeader() {
        CommandListDto out = TranslationService.withDateHeaderForJavaDates(noDateArgs(), javaWith("class A { int d; }\n"));
        assertThat(out.cppDateHeader()).isNull();
    }

    @Test
    @DisplayName("번역 입력의 날짜 안내는 C++ 에만, 경로 그대로 쓰라고 한다")
    void dateHeaderNoteOnlyForCpp() {
        CommandListDto list = TranslationService.withDateHeaderForJavaDates(noDateArgs(), javaWith("import java.time.LocalDate;\n"));
        assertThat(TranslationService.dateHeaderNote(list, SourceLanguage.CPP)).contains("src/delivery/date.h", "#include \"delivery/date.h\"");
        assertThat(TranslationService.dateHeaderNote(list, SourceLanguage.PYTHON)).isEmpty();
        assertThat(TranslationService.dateHeaderNote(noDateArgs(), SourceLanguage.CPP)).isEmpty();
    }

    @Test
    @DisplayName("날짜 인자가 없어도 헤더 경로가 있으면 서버가 date.h 를 만들고, 모델이 줄여 쓴 include 는 진짜 경로로 고친다")
    void serverMakesHeaderAndFixesShortInclude() {
        DevDraftDto java = javaWith("import java.time.LocalDate;\n");
        CommandListDto list = TranslationService.withDateHeaderForJavaDates(noDateArgs(), java);
        OutputTranslationDto t = new OutputTranslationDto(List.of(
                new FileDraft("src/delivery/packing_desk.h", "#pragma once\n#include \"date.h\"\nclass PackingDesk { Date d; };\n"),
                new FileDraft("src/delivery/packing_stock_report.h", "#pragma once\n#include \"other/date.h\"\nstruct R { DateTime t; };\n")), List.of());
        DevDraftDto out = TranslationService.assembleOutput(java, t, SourceLanguage.CPP, list, new OutputMainService());
        assertThat(out.files()).extracting(FileDraft::path).contains("src/delivery/date.h");
        String desk = out.files().stream().filter(f -> f.path().equals("src/delivery/packing_desk.h")).findFirst().orElseThrow().content();
        String report = out.files().stream().filter(f -> f.path().equals("src/delivery/packing_stock_report.h")).findFirst().orElseThrow().content();
        assertThat(desk).contains("#include \"delivery/date.h\"").doesNotContain("#include \"date.h\"");
        assertThat(report).contains("#include \"delivery/date.h\"").doesNotContain("other/date.h");
    }

    @Test
    @DisplayName("재번역에 주는 컴파일 오류는 서로 다른 오류를 여러 개(최대 4개) 적는다")
    void compileProblemListsSeveralErrors() {
        var diags = List.of(
                new CodeRunner.CompileDiagnostic("src/a.h", 3, 1, "error", "date.h: No such file or directory"),
                new CodeRunner.CompileDiagnostic("src/a.h", 3, 1, "error", "date.h: No such file or directory"),
                new CodeRunner.CompileDiagnostic("src/b.cpp", 9, 2, "error", "'Date' does not name a type"),
                new CodeRunner.CompileDiagnostic("src/b.cpp", 10, 2, "warning", "unused"));
        String s = DevRunService.problem(new CodeRunner.RunResult(false, List.of(), 0, 0, List.of(), diags, 0));
        assertThat(s).isEqualTo("컴파일되지 않습니다 (src/a.h:3 date.h: No such file or directory ; src/b.cpp:9 'Date' does not name a type)");
    }
}
