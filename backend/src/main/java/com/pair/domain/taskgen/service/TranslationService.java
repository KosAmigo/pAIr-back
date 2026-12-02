package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.dto.TranslationDto;
import com.pair.global.config.TaskGenTranslateProperties;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Java 과제의 코드(시작 코드·공개 테스트·숨은 테스트·정답·다른 풀이·오답)를 Python 이나 C++ 로 옮긴다(설계 2단계 번역).
 * 제목·설명·요구사항·예시 표·NOTES.md·자료·판단 지점·정답 설명은 옮기지 않고 원본 글을 그대로 쓴다.
 * 모델 호출은 TaskGenAiService(= ModelClient)로 하고, 모델 이름·추론 강도·출력 한도는 pair.taskgen.translate.* 설정이다.
 */
@Service
@RequiredArgsConstructor
public class TranslationService {

    /** 번역 결과: 번역한 초안과 이 호출의 토큰 기록 */
    record Translated(DevDraftDto draft, StageUsageDto usage) {}

    private static final String SYSTEM = """
            당신은 개발 과제의 코드를 다른 프로그래밍 언어로 옮기는 번역가입니다. 입력은 Java 로 만든 과제의 코드(시작 코드, 공개 테스트, 숨은 테스트, 정답, 다른 풀이, 오답)이고, 이것을 %s 로 옮깁니다.
            목표는 완전히 같은 문제입니다. 응시자가 어느 언어를 골라도 같은 결함을 같은 테스트가 잡아야 합니다. 제목·설명·요구사항·NOTES.md 같은 글은 서버가 그대로 쓰므로 옮기지 않습니다. 코드만 옮깁니다.
            규칙:
            - 파일은 하나씩 대응시킵니다. 시작 코드는 시작 코드로, 공개 테스트는 공개 테스트로(files), 숨은 테스트는 hiddenTests 로, 정답은 solution 으로(바뀐 src 파일 전체), 다른 풀이는 altSolutions, 오답은 wrongFixes 로 옮깁니다. 개수와 순서는 원본과 같게 합니다.
            - 테스트 이름은 같은 말을 그 언어의 이름 규칙으로 바꿉니다(pointsPerItem → test_points_per_item(Python) → TEST(스위트, PointsPerItem)(C++)). 테스트를 더하거나 빼거나 합치지 않고, 테스트마다 코드 안의 숫자·문자열 값(입력과 기대값)을 원본과 똑같이 둡니다.
            - 시작 코드는 원본과 같은 결함을 같은 방식으로 갖습니다. 결함을 고치거나 새 결함을 만들지 않습니다. 공개 테스트는 통과하고 원본에서 실패하는 숨은 테스트가 같은 이름으로 실패해야 합니다.
            - 정답과 다른 풀이는 모든 테스트를 통과하고, 오답은 원본에서 실패하는 것과 같은 테스트가 실패합니다.
            - 공개 클래스·함수의 이름과 매개변수 수는 원본과 대응시킵니다(이름 규칙 변환만 허용: Python 의 함수·메서드는 snake_case, 클래스 이름은 그대로. 유틸 클래스는 모듈(파일)이나 클래스 어느 쪽이든 됩니다).
            - 결함이나 정답을 알리는 주석은 쓰지 않습니다. 외부 라이브러리, 파일, 네트워크는 쓰지 않습니다.
            - 이 언어에서 값이 달라질 수 있는 기능(소수 연산, 음수의 나눗셈·나머지, 정수 넘침, 반올림 함수, 시간대)은 쓰지 않습니다. 원본이 쓰지 않는 것은 번역에서도 쓰지 않습니다.
            %s
            언어별 규칙 표(같은 칸의 값을 그대로 따릅니다):
            %s
            출력은 JSON 하나입니다: files, hiddenTests, solution, altSolutions, wrongFixes. 모든 파일은 path 와 content(파일 전체 내용)를 가집니다.""";

    private static final String PYTHON_RULES = """
            Python 규칙: 테스트는 pytest 의 test_ 로 시작하는 일반 함수이고 assert 를 씁니다(parametrize·fixture·클래스 없이). 시작 코드는 src/<패키지>/<모듈>.py, 테스트는 test/<패키지>/test_<모듈>.py 이고,
            import 는 from <패키지>.<모듈> import ... 꼴입니다(__init__.py 를 만들지 않습니다). 금액은 int, 목록·맵은 list·dict, 레코드는 @dataclass(frozen=True), 날짜·시각은 datetime.date·naive datetime.datetime 입니다.
            Python 다운 코드로 씁니다(Java 를 글자 그대로 옮기지 않습니다): 함수·메서드·변수·매개변수는 snake_case(getTotal → total 속성이나 total() 함수, get_total() 같은 Java식 getter 금지),
            List<…>·Map<…>·ArrayList·new 같은 Java 문법과 타입 이름은 쓰지 않고 list·dict·set 과 리스트 컴프리헨션을 씁니다. 테스트가 부르는 함수·클래스는 원본과 같은 이름(snake_case 변환만)이어야 합니다.""";

    private static final String CPP_RULES = """
            C++ 규칙: C++20 이고 테스트는 GoogleTest(#include <gtest/gtest.h>)의 TEST(스위트, 케이스)입니다. main() 을 쓰지 않습니다(gtest_main 이 붙습니다). 시작 코드는 src/<패키지>/x.h(#pragma once)와 x.cpp,
            테스트는 test/<패키지>/x_test.cpp 이고 Java 테스트 클래스 하나마다 파일 하나, 스위트 이름은 Java 테스트 클래스 이름입니다. include 는 #include "<패키지>/x.h" 꼴입니다.
            정답·다른 풀이·오답에서 .cpp 의 함수·생성자 선언(이름, 매개변수 타입)을 바꾸면 짝이 되는 .h 도 같은 묶음에 넣습니다(.cpp 만 내면 헤더와 안 맞아 컴파일되지 않습니다). 선언을 바꾸지 않으면 .cpp 정의를 시작 코드 헤더의 선언 그대로 씁니다.
            모든 .cpp 가 한 실행 파일로 함께 컴파일되므로 파일 안에서만 쓰는 함수·상수는 익명 namespace 나 static 으로 둡니다. 금액은 long long, 목록·맵은 std::vector·std::map, 레코드는 struct + operator==,
            날짜는 (y, m, d) 를 가진 직접 만든 struct 이고, 시각은 (y, m, d, h, min) 을 가진 직접 만든 struct 입니다.
            날짜 계산(더하기·빼기·요일·월말·영업일)은 std::chrono 달력 연산(year_month, year_month_day 의 operator/, sys_days 산술, 월 더하기)을 쓰지 않고, 정수 일수(1970-01-01부터 며칠)로 바꾸는 직접 만든 작은 함수(daysFromCivil·civilFromDays 꼴)로 계산합니다.
            이 컴파일러에서는 chrono 달력 연산이 컴파일되지 않습니다.
            C++ 다운 코드로 씁니다: vector·map·string 같은 큰 인자는 const& 로 받고(값만 읽을 때), 컨테이너는 STL 을 쓰며 반복은 range-for 를 씁니다. new·delete 를 직접 쓰지 않습니다(값 타입이나 std::vector 를 씁니다).
            getTotal() 같은 Java식 getter 를 만들지 말고 struct 의 멤버나 total() 처럼 이름만 씁니다. 테스트가 부르는 함수·클래스 이름은 원본과 같은 이름(대소문자·밑줄 변환만)이어야 합니다.""";

    private final TaskGenAiService ai;
    private final TaskGenTranslateProperties cfg;

    private static final Pattern IDENT = Pattern.compile("[A-Za-z_]\\w*");

    /**
     * 필러 파일(src 중 테스트·정답·오답·다른 풀이가 직접·간접으로 쓰지 않는 파일)은 따로 번역한다.
     * 한 번에 옮기면 출력이 한도를 넘어 JSON 이 잘렸다. 없으면 빈 목록
     */
    static List<DevDraftDto.FileDraft> fillerFiles(DevDraftDto java) {
        List<DevDraftDto.FileDraft> src = javaSources(java.files()).stream().filter(f -> f.path().startsWith("src/") && f.content() != null).toList();
        Set<String> used = new HashSet<>();
        List<String> roots = new ArrayList<>();
        javaSources(java.files()).stream().filter(f -> f.path().startsWith("test/") && f.content() != null).forEach(f -> roots.add(f.content()));
        nz(java.hiddenTests()).stream().filter(f -> f != null && f.content() != null).forEach(f -> roots.add(f.content()));
        nz(java.solution()).stream().filter(f -> f != null && f.content() != null).forEach(f -> roots.add(f.content()));
        nz(java.altSolutions()).stream().filter(x -> x != null).flatMap(x -> nz(x.files()).stream()).filter(f -> f != null && f.content() != null).forEach(f -> roots.add(f.content()));
        nz(java.wrongFixes()).stream().filter(x -> x != null).flatMap(x -> nz(x.files()).stream()).filter(f -> f != null && f.content() != null).forEach(f -> roots.add(f.content()));
        roots.forEach(c -> idents(c, used));
        Set<String> core = new HashSet<>();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (var f : src) {
                if (core.contains(f.path()) || !used.contains(LanguageRuleService.stem(f.path()))) continue;
                core.add(f.path());
                idents(f.content(), used);
                grew = true;
            }
        }
        return src.stream().filter(f -> !core.contains(f.path())).toList();
    }

    private static void idents(String code, Set<String> out) {
        var m = IDENT.matcher(code);
        while (m.find()) out.add(m.group());
    }

    /** feedback: 앞 시도가 통과하지 못한 검사들(이름: 설명). 처음에는 빈 글 */
    Translated translate(DevDraftDto java, SourceLanguage target, String feedback) {
        String label = LanguageRuleService.label(target);
        String system = SYSTEM.formatted(label, target == SourceLanguage.PYTHON ? PYTHON_RULES : CPP_RULES, LanguageRuleService.RULES_TABLE);
        List<DevDraftDto.FileDraft> fillers = fillerFiles(java);
        long started = System.nanoTime();
        DevDraftDto core = java;
        if (!fillers.isEmpty()) {
            Set<String> paths = new HashSet<>();
            fillers.forEach(f -> paths.add(f.path()));
            core = withFiles(java, nz(java.files()).stream().filter(f -> f == null || !paths.contains(f.path())).toList());
        }
        TaskGenAiService.Output<TranslationDto> out = ai.generate(cfg.model(), system, input(core, label, feedback), TranslationDto.class, cfg.maxTokens(), cfg.effort());
        TranslationDto result = out.value();
        long inTokens = out.inputTokens(), outTokens = out.outputTokens();
        if (!fillers.isEmpty()) {
            String fillerSystem = system + "\n이번 입력은 다른 파일이 쓰지 않는 독립된 파일들입니다. files 에 이 파일들만 옮기고, hiddenTests·solution·altSolutions·wrongFixes 는 빈 목록으로 둡니다.";
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("language", label);
            m.put("files", fillers);
            String fillerInput = "아래 Java 파일들을 " + label + " 로 옮겨 주세요(독립된 파일).\n" + StageCallService.json(m);
            TaskGenAiService.Output<TranslationDto> f = ai.generate(cfg.model(), fillerSystem, fillerInput, TranslationDto.class, cfg.maxTokens(), cfg.effort());
            List<DevDraftDto.FileDraft> files = new ArrayList<>(nz(result.files()));
            files.addAll(nz(f.value().files()));
            result = new TranslationDto(files, result.hiddenTests(), result.solution(), result.altSolutions(), result.wrongFixes());
            inTokens += f.inputTokens();
            outTokens += f.outputTokens();
        }
        long seconds = Math.round((System.nanoTime() - started) / 1e9);
        StageUsageDto usage = new StageUsageDto("TRANSLATE_" + target.name(), cfg.model(), cfg.effort(), inTokens, outTokens, seconds);
        return new Translated(assemble(java, result), usage);
    }

    private static DevDraftDto withFiles(DevDraftDto d, List<DevDraftDto.FileDraft> files) {
        return new DevDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.answer(), files, d.hiddenTests(),
                d.solution(), d.difficulty(), d.competencies(), d.trapKeywords(), d.wrongFixes(), d.taskFollowUp(), d.altSolutions(), d.judgmentPoints(), d.hiddenFlaws());
    }

    /** 모델에 보내는 입력: 번역할 Java 코드만(글은 보내지 않는다) + 앞 시도의 실패 */
    static String input(DevDraftDto java, String label, String feedback) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("language", label);
        m.put("files", javaSources(java.files()));
        m.put("hiddenTests", nz(java.hiddenTests()));
        m.put("solution", nz(java.solution()));
        m.put("altSolutions", nz(java.altSolutions()));
        m.put("wrongFixes", nz(java.wrongFixes()));
        StringBuilder sb = new StringBuilder("아래 Java 과제 코드를 ").append(label).append(" 로 옮겨 주세요.\n").append(StageCallService.json(m));
        if (feedback != null && !feedback.isBlank()) {
            sb.append("\n\n앞서 옮긴 결과는 아래 검사를 통과하지 못했습니다. 이 문제를 고쳐 처음부터 다시 옮겨 주세요.\n").append(feedback);
        }
        return sb.toString();
    }

    private static List<DevDraftDto.FileDraft> javaSources(List<DevDraftDto.FileDraft> files) {
        return nz(files).stream().filter(f -> f != null && f.path() != null && SourceLanguage.isAnySource(f.path())).toList();
    }

    /** 원본 글과 번역한 코드를 합친 초안. 오답·다른 풀이의 사유 글은 원본 것을 쓴다(번역하지 않는다) */
    static DevDraftDto assemble(DevDraftDto java, TranslationDto t) {
        List<DevDraftDto.FileDraft> files = new ArrayList<>(nz(t.files()).stream().filter(f -> f != null).toList());
        nz(java.files()).stream().filter(f -> f != null && f.path() != null && !SourceLanguage.isAnySource(f.path())).forEach(files::add);
        List<DevDraftDto.FileDraft> hidden = nz(t.hiddenTests()).stream().filter(f -> f != null).toList();
        List<DevDraftDto.AltSolution> alts = keepNotes(nz(java.altSolutions()), nz(t.altSolutions()));
        List<DevDraftDto.WrongFix> wrongs = keepReasons(nz(java.wrongFixes()), nz(t.wrongFixes()));
        DevDraftDto assembled = new DevDraftDto(java.title(), java.summary(), java.code(), java.category(), java.description(), java.requirements(), java.answer(),
                files, hidden, nz(t.solution()).stream().filter(f -> f != null).toList(), java.difficulty(), java.competencies(), java.trapKeywords(),
                wrongs, java.taskFollowUp(), alts, java.judgmentPoints(), flaws(java, hidden));
        // 요구사항의 "만들 기능" 시그니처·매개변수·예시 이름과 설명의 메서드 이름을 그 언어판 코드 이름으로(글 자체는 번역하지 않는다)
        SourceLanguage lang = SourceLanguage.of(nz(t.files()).stream().filter(f -> f != null && f.path() != null).map(DevDraftDto.FileDraft::path).toList());
        return VariantTextService.localize(assembled, lang);
    }

    private static List<DevDraftDto.AltSolution> keepNotes(List<DevDraftDto.AltSolution> original, List<DevDraftDto.AltSolution> translated) {
        if (original.size() != translated.size()) return translated;
        List<DevDraftDto.AltSolution> out = new ArrayList<>();
        for (int i = 0; i < original.size(); i++) out.add(new DevDraftDto.AltSolution(original.get(i).note(), nz(translated.get(i) == null ? null : translated.get(i).files())));
        return out;
    }

    private static List<DevDraftDto.WrongFix> keepReasons(List<DevDraftDto.WrongFix> original, List<DevDraftDto.WrongFix> translated) {
        if (original.size() != translated.size()) return translated;
        List<DevDraftDto.WrongFix> out = new ArrayList<>();
        for (int i = 0; i < original.size(); i++) out.add(new DevDraftDto.WrongFix(original.get(i).reason(), nz(translated.get(i) == null ? null : translated.get(i).files())));
        return out;
    }

    /** 숨은 결함이 잡히는 테스트 이름(caughtBy)을 번역본의 테스트 이름으로 바꾼다. 못 찾으면 원본 이름 그대로(검사가 알린다) */
    private static List<DevDraftDto.HiddenFlaw> flaws(DevDraftDto java, List<DevDraftDto.FileDraft> hidden) {
        if (java.hiddenFlaws() == null) return null;
        Map<String, String> names = new LinkedHashMap<>();
        for (String n : GenTextService.testNames(hidden)) names.putIfAbsent(LanguageRuleService.canonical(n), n);
        return java.hiddenFlaws().stream().map(f -> {
            if (f == null || f.caughtBy() == null) return f;
            String mapped = names.get(LanguageRuleService.canonical(f.caughtBy().strip().replaceAll("\\(\\)$", "")));
            return mapped == null ? f : new DevDraftDto.HiddenFlaw(f.description(), f.verifyWith(), mapped);
        }).toList();
    }
}
