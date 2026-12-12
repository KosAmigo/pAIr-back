package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.OutputTranslationDto;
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
import java.util.stream.Stream;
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

    /** std 알고리즘·함수와 같은 이름의 멤버 때문에 생기는 이름 충돌과, Java 필드·getter 같은 이름·C++ 예약어 이름 규칙(두 C++ 규칙 글이 함께 쓴다) */
    static final String CPP_NAME_RULES = """
            이름 충돌: 클래스에 std 알고리즘·함수와 같은 이름의 멤버(remove, find, count, sort, min, max, swap, distance, size, begin, end, erase, insert 등)가 있으면, 그 클래스 안에서 표준 함수를 부를 때는 std:: 를 붙입니다(std::remove, std::find, std::sort). 안 붙이면 멤버가 먼저 잡혀 컴파일되지 않습니다. 이 경우의 std:: 는 허용입니다.
            Java 의 private 도우미 메서드나 필드 이름이 표준 함수와 같으면(remove, find, count, size 등) C++ 에서는 겹치지 않는 이름(removeEntry, findIndex)으로 바꿔 옮기고 그 호출도 함께 바꿉니다. 공개 api(테스트·Main 이 부르는 메서드)는 세 언어 이름이 같아야 하므로 바꾸지 않습니다.
            필드·getter 이름: Java 필드와 getter 이름이 같으면(예: 필드 name, 메서드 name()) C++ 필드는 이름 뒤에 _ 를 붙이고(name_) 메서드는 원래 이름(name())으로 둡니다. 이름이 C++ 예약어(template, delete, new, class, operator, register, union, friend, namespace, typename, this, default 등)이면 필드는 이름Value_(templateValue_), 메서드는 이름Value()(templateValue()) 로 한 규칙으로 바꿉니다. 같은 이름의 필드와 메서드를 둘 다 template_ 로 옮기지 않습니다. 테스트나 Main 이 부르는 공개 메서드 이름은 원본·Main 이 부르는 모양과 맞춥니다.""";

    private static final String CPP_RULES = """
            C++ 규칙: C++20 이고 테스트는 GoogleTest(#include <gtest/gtest.h>)의 TEST(스위트, 케이스)입니다. main() 을 쓰지 않습니다(gtest_main 이 붙습니다). 시작 코드는 src/<패키지>/x.h(#pragma once)와 x.cpp,
            테스트는 test/<패키지>/x_test.cpp 이고 Java 테스트 클래스 하나마다 파일 하나, 스위트 이름은 Java 테스트 클래스 이름입니다. include 는 #include "<패키지>/x.h" 꼴입니다.
            정답에서 .cpp 의 함수·생성자 선언(이름, 매개변수 타입)을 바꾸면 짝이 되는 .h 도 같은 묶음에 넣습니다(.cpp 만 내면 헤더와 안 맞아 컴파일되지 않습니다). 선언을 바꾸지 않으면 .cpp 정의를 시작 코드 헤더의 선언 그대로 씁니다.
            모든 .cpp 가 한 실행 파일로 함께 컴파일되므로 파일 안에서만 쓰는 함수·상수는 익명 namespace 나 static 으로 둡니다. 금액은 long long, 목록·맵은 vector·map, 레코드는 struct + operator==,
            std 표기: 모든 .cpp(테스트 파일 포함)는 #include 들 바로 아래에 using namespace std; 한 줄을 두고 본문에서 std:: 를 쓰지 않습니다(vector, string, to_string, invalid_argument 처럼 씁니다). 헤더(.h)에는 using namespace 를 쓰지 않고 std::vector, std::string 처럼 std:: 를 그대로 붙입니다.
            날짜는 (y, m, d) 를 가진 직접 만든 struct 이고, 시각은 (y, m, d, h, min) 을 가진 직접 만든 struct 입니다.
            날짜 계산(더하기·빼기·요일·월말·영업일)은 std::chrono 달력 연산(year_month, year_month_day 의 operator/, sys_days 산술, 월 더하기)을 쓰지 않고, 정수 일수(1970-01-01부터 며칠)로 바꾸는 직접 만든 작은 함수(daysFromCivil·civilFromDays 꼴)로 계산합니다.
            이 컴파일러에서는 chrono 달력 연산이 컴파일되지 않습니다.
            C++ 다운 코드로 씁니다: vector·map·string 같은 큰 인자는 const& 로 받고(값만 읽을 때), 컨테이너는 STL 을 쓰며 반복은 range-for 를 씁니다. new·delete 를 직접 쓰지 않습니다(값 타입이나 vector 를 씁니다).
            getTotal() 같은 Java식 getter 를 만들지 말고 struct 의 멤버나 total() 처럼 이름만 씁니다. 테스트가 부르는 함수·클래스 이름은 원본과 같은 이름(대소문자·밑줄 변환만)이어야 합니다.
            """ + CPP_NAME_RULES;

    /** 출력 비교형: 클래스만 옮긴다. Main 과 사례는 서버가 만들고, 같은 입력에서 Java 와 같은 출력이 나와야 한다 */
    private static final String OUTPUT_SYSTEM = """
            당신은 출력 비교형 개발 과제의 클래스 코드를 다른 프로그래밍 언어로 옮기는 번역가입니다. 입력은 Java 로 만든 과제의 클래스(시작 코드, 정답)와 명령 목록이고, 이것을 %s 로 옮깁니다.
            채점 방식: 서버가 명령 목록으로 그 언어의 진입 파일(Main)을 만들어 객체 하나를 만들고 입력 줄마다 메서드를 부르며, 사례 입력을 표준 입력으로 넣어 나온 출력 줄을 Java 의 기대 출력과 비교합니다.
            목표는 완전히 같은 문제입니다. 같은 입력이면 시작 코드와 정답 모두 Java 와 줄마다 같은 출력을 내야 합니다. 제목·설명·요구사항·NOTES.md·사례 파일은 서버가 그대로 쓰므로 옮기지 않습니다.
            규칙:
            - 클래스만 옮깁니다. 진입 파일(Main), 사례 파일은 쓰지 않습니다. 시작 코드는 files, 정답은 solution(바뀐 src 파일 전체)으로 옮깁니다. 다른 풀이와 오답은 옮기지 않습니다.
            - 아래 [Main 이 부르는 모양]을 정확히 지킵니다: 파일 경로, 클래스 이름, 생성자 인자, 메서드 이름과 인자 타입, 반환 타입. 어기면 Main 과 함께 컴파일되지 않습니다.
            - 시작 코드는 원본과 같은 결함을 같은 방식으로 갖습니다. 결함을 고치거나 새 결함을 만들지 않습니다. 원본 시작 코드에서 예외(UnsupportedOperationException "TODO")만 던지는 아직 만들지 않은 기능은 번역 시작 코드에서도 몸체 첫 문장에서 예외를 던집니다(Python raise NotImplementedError("TODO"), C++ throw logic_error("TODO"); 와 #include <stdexcept>). 빈 목록·0·기본값을 돌려주게 채우지 않습니다(Main 이 그 줄에 ERROR 를 내야 원본과 같습니다).
            - 정답은 Java 정답과 같은 출력을, 시작 코드는 Java 시작 코드와 같은 출력(같은 입력에서 같은 값으로 틀림, 같은 ERROR)을 냅니다.
            - 출력에 보이는 목록의 순서는 Java 와 같게 합니다(정렬 기준, 넣은 순서 유지). 순서 없는 모음(Python set, C++ unordered_map·unordered_set)의 순서를 출력에 쓰지 않습니다.
            - 원본 이름이 그 언어의 예약어(C++ register·delete·default·new·union, Python pass·from·global·lambda 등)라 쓸 수 없으면 필드·변수·매개변수는 끝에 밑줄 하나만 붙입니다(register → register_). 같은 이름의 getter 가 있으면 C++ 규칙의 필드·getter 이름 규칙을 따릅니다. Main 이 부르는 메서드 이름은 바꾸지 않습니다.
            - Java 의 오버로드(같은 이름, 매개변수 수만 다름)는 C++ 에서는 오버로드나 기본 인자로, Python 에서는 기본 인자로 옮깁니다.
            - 메서드는 출력하지 않고 입력을 읽지 않습니다(Main 이 둘 다 합니다). 결함이나 정답을 알리는 주석은 쓰지 않습니다. 외부 라이브러리, 파일, 네트워크는 쓰지 않습니다.
            - 이 언어에서 값이 달라질 수 있는 기능(소수 연산, 음수의 나눗셈·나머지, 정수 넘침, 반올림 함수, 시간대)은 쓰지 않습니다. 원본이 쓰지 않는 것은 번역에서도 쓰지 않습니다.
            %s
            언어별 규칙 표(같은 칸의 값을 그대로 따릅니다):
            %s
            출력은 JSON 하나입니다: files, solution. 모든 파일은 path 와 content(파일 전체 내용)를 가집니다.""";

    private static final String PYTHON_OUTPUT_RULES = """
            Python 규칙: 클래스 파일은 src/<패키지>/<모듈>.py 이고 import 는 from <패키지>.<모듈> import ... 꼴입니다(__init__.py 를 만들지 않습니다). 금액은 int, 목록·맵은 list·dict, 레코드는 @dataclass(frozen=True), 날짜·시각은 datetime.date·naive datetime.datetime 입니다.
            Python 다운 코드로 씁니다(Java 를 글자 그대로 옮기지 않습니다): 함수·메서드·변수·매개변수는 snake_case(get_total() 같은 Java식 getter 금지), List<…>·Map<…>·ArrayList·new 같은 Java 문법과 타입 이름은 쓰지 않고 list·dict 와 리스트 컴프리헨션을 씁니다.
            Main 이 부르는 메서드는 Java 이름의 snake_case 입니다(addItem → add_item).""";

    private static final String CPP_OUTPUT_RULES = """
            C++ 규칙: C++20 이고 main() 을 쓰지 않습니다(서버가 만든 main.cpp 가 있습니다). 클래스는 src/<패키지>/x.h(#pragma once)와 x.cpp 이고, include 는 #include "<패키지>/x.h" 꼴입니다. Main 이 부르는 클래스는 namespace 없이 전역에 둡니다. 파일 이름은 모든 파일이 snake_case 입니다(OrderCheckout → order_checkout.h, 필요한 파일이든 아니든 같은 규칙).
            날짜·시각 타입(Date, DateTime)을 쓰는 헤더는 날짜 헤더를 #include 합니다.
            정답·다른 풀이·오답에서 .cpp 의 함수·생성자 선언(이름, 매개변수 타입)을 바꾸면 짝이 되는 .h 도 같은 묶음에 넣습니다. 선언을 바꾸지 않으면 .cpp 정의를 시작 코드 헤더의 선언 그대로 씁니다.
            모든 .cpp 가 한 실행 파일로 함께 컴파일되므로 파일 안에서만 쓰는 함수·상수는 익명 namespace 나 static 으로 둡니다. 금액은 long long, 목록·맵은 vector·map, 레코드는 struct + operator== 입니다.
            std 표기: 모든 .cpp 는 #include 들 바로 아래에 using namespace std; 한 줄을 두고 본문에서 std:: 를 쓰지 않습니다(vector, string, to_string, logic_error 처럼 씁니다). 헤더(.h)에는 using namespace 를 쓰지 않고 std::vector, std::string 처럼 std:: 를 그대로 붙입니다.
            날짜는 날짜 헤더의 struct(멤버 int y, m, d 순서), 시각은 struct(멤버 int y, m, d, h, min 순서)이고 Main 이 집합 초기화({y, m, d})로 만듭니다. 날짜 헤더 파일(Date, DateTime 정의)은 서버가 만들어 넣으므로 만들지 않습니다(files 에 넣어도 버려집니다). Date 와 DateTime 은 ==, <, > 같은 비교 연산자를 이미 갖습니다. 날짜 타입을 쓰는 파일은 날짜 헤더를 #include 만 합니다. include 경로는 입력의 [Main 이 부르는 모양]이나 [날짜 헤더]에 적힌 경로 그대로 쓰고 "date.h" 처럼 줄여 쓰지 않습니다. 그 경로가 입력 어디에도 없으면 서버가 날짜 헤더를 만들지 않으니 Date 를 쓰지 말고 y, m, d 정수나 파일 안의 작은 struct 로 처리합니다.
            날짜 계산(더하기·빼기·요일·월말·영업일)은 std::chrono 달력 연산(year_month, year_month_day 의 operator/, sys_days 산술, 월 더하기)을 쓰지 않고, 정수 일수(1970-01-01부터 며칠)로 바꾸는 직접 만든 작은 함수(daysFromCivil·civilFromDays 꼴)로 계산합니다. 이 컴파일러에서는 chrono 달력 연산이 컴파일되지 않습니다.
            C++ 다운 코드로 씁니다: vector·map·string 같은 큰 인자는 const& 로 받고(값만 읽을 때), 반복은 range-for 를 씁니다. new·delete 를 직접 쓰지 않습니다. getTotal() 같은 Java식 getter 를 만들지 않습니다(Main 이 부르는 메서드 이름은 Java 그대로).
            """ + CPP_NAME_RULES;

    private final TaskGenAiService ai;
    private final TaskGenTranslateProperties cfg;

    private static final Pattern IDENT = Pattern.compile("[A-Za-z_]\\w*");

    /**
     * 필러 파일(src 중 테스트·정답·오답·다른 풀이가 직접·간접으로 쓰지 않는 파일)은 따로 번역한다.
     * 한 번에 옮기면 출력이 한도를 넘어 JSON 이 잘렸다. 없으면 빈 목록
     */
    static List<DevDraftDto.FileDraft> fillerFiles(DevDraftDto java) {
        List<DevDraftDto.FileDraft> src = javaSources(java.files()).stream().filter(f -> f.path().startsWith("src/") && f.content() != null
                && !(java.outputTask() && com.pair.infra.sandbox.OutputCases.isFixed(f.path()))).toList();
        Set<String> used = new HashSet<>();
        List<String> roots = new ArrayList<>();
        javaSources(java.files()).stream().filter(f -> f.path().startsWith("test/") && f.content() != null).forEach(f -> roots.add(f.content()));
        if (java.outputTask()) javaSources(java.files()).stream().filter(f -> com.pair.infra.sandbox.OutputCases.isFixed(f.path()) && f.content() != null).forEach(f -> roots.add(f.content()));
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

    /** task_gen_calls 에 저장하는 번역 호출의 단계 이름(label 은 대상 언어). 생성 내용 조회는 이 단계를 읽지 않는다 */
    static final String CALL_STAGE = "TRANSLATE";

    /**
     * 번역 모델 호출 1번. 생성 작업 안에서 불리면 결과를 task_gen_calls 에 저장하고, 이어 하기로 다시 돌 때 같은 입력(해시, nth)이면 저장된 결과를 쓴다
     * (실패 원인 진단과 번역비 절약). 작업 밖(테스트, 이미 만든 과제에 언어판 붙이기)이면 저장하지 않고 그냥 부른다
     */
    <T> TaskGenAiService.Output<T> call(SourceLanguage target, String system, String user, Class<T> type) {
        JobCallService saved = JobCallService.current();
        if (saved == null) return ai.generate(cfg.model(), system, user, type, cfg.maxTokens(), cfg.effort());
        String hash = JobCallService.hash(cfg.model(), cfg.effort(), cfg.maxTokens(), system, user, type.getName());
        saved.throwIfCanceled(); // StageCallService 와 같게: 취소된 작업이면 번역 호출을 더 보내지 않는다
        int nth = saved.nextNth(hash);
        var stored = saved.find(hash, nth);
        if (stored.isPresent()) {
            var value = saved.read(stored.get(), type);
            if (value.isPresent()) {
                var c = stored.get();
                saved.markReused();
                return new TaskGenAiService.Output<>(value.get(), c.getInputTokens(), c.getOutputTokens(), c.getCachedInputTokens(), c.getCacheWriteInputTokens(), false);
            }
        }
        TaskGenAiService.Output<T> out = ai.generate(cfg.model(), system, user, type, cfg.maxTokens(), cfg.effort());
        saved.save(hash, nth, CALL_STAGE, target.name(), cfg.model(), out.value(), out.inputTokens(), out.outputTokens(), out.cachedInputTokens(), out.cacheWriteTokens(),
                StageUsageDto.DIRECT, 0);
        return out;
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
        TaskGenAiService.Output<TranslationDto> out = call(target, system, input(core, label, feedback), TranslationDto.class);
        TranslationDto result = out.value();
        long inTokens = out.inputTokens(), outTokens = out.outputTokens();
        if (!fillers.isEmpty()) {
            String fillerSystem = system + "\n이번 입력은 다른 파일이 쓰지 않는 독립된 파일들입니다. files 에 이 파일들만 옮기고, hiddenTests·solution·altSolutions·wrongFixes 는 빈 목록으로 둡니다.";
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("language", label);
            m.put("files", fillers);
            String fillerInput = "아래 Java 파일들을 " + label + " 로 옮겨 주세요(독립된 파일).\n" + StageCallService.json(m);
            TaskGenAiService.Output<TranslationDto> f = call(target, fillerSystem, fillerInput, TranslationDto.class);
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

    /**
     * 출력 비교형 Java 과제의 클래스를 target 언어로 옮긴다. 다른 파일이 쓰지 않는 클래스(관련 적은 자료)는 따로 옮긴다.
     * 결과 초안: 번역한 클래스 + 그 언어의 Main(명령 목록으로 생성, 읽기 전용) + Java 의 글·사례 파일 그대로
     */
    Translated translateOutput(DevDraftDto java, SourceLanguage target, String feedback, OutputMainService mains) {
        return translateOutput(java, target, feedback, mains, new OutputRetry());
    }

    /**
     * 다시 번역할 때 쓰는 앞 시도의 번역(M8): 컴파일 오류가 필러 파일에서만 났으면 그 필러만 다시 옮기고 나머지는 앞 번역을 그대로 쓴다.
     * 같은 필러가 또 같은 오류면 그 필러를 더 단순하게 옮기게 한다(한 번)
     */
    static final class OutputRetry {
        private OutputTranslationDto last;
        private Set<String> fillerKeys = Set.of();
        private Set<String> narrowed = Set.of();
        private boolean simplified;

        /** 이 피드백으로 필러만 다시 옮길 수 있고 아직 "더 단순하게" 시도를 안 했으면 true(같은 오류라도 한 번 더 해 볼 만하다) */
        boolean simplerTryLeft(String feedback) {
            return last != null && !simplified && !fillersToRedo(feedback, fillerKeys).isEmpty();
        }
    }

    /** 필러 파일을 짝 맞추는 키: 확장자 뗀 파일 이름에서 밑줄을 빼고 소문자로(Java 필러 이름 ↔ py/cpp/h 파일) */
    public static String fileKey(String path) {
        return LanguageRuleService.stem(path).replace("_", "").toLowerCase(java.util.Locale.ROOT);
    }

    private static final Pattern FILE_REF = Pattern.compile("([A-Za-z_]\\w*)\\.(?:h|hpp|cpp|py)\\b");

    /**
     * 피드백이 가리키는 파일이 전부 필러 파일이면 그 필러 키들을, 아니면(핵심 파일이나 파일을 안 가리키는 실패가 있으면) 빈 집합을 돌려준다.
     * "- 이름: 설명" 마디마다 본다. 경고·고칠 방향 마디는 건너뛴다
     */
    static Set<String> fillersToRedo(String feedback, Set<String> fillerKeys) {
        Set<String> redo = new HashSet<>();
        if (feedback == null || feedback.isBlank() || fillerKeys.isEmpty()) return Set.of();
        for (String segment : feedback.split("(?m)^- ")) {
            if (segment.isBlank() || segment.startsWith("(경고)") || segment.startsWith("고칠 방향")) continue;
            Set<String> refs = new HashSet<>();
            var m = FILE_REF.matcher(segment);
            while (m.find()) refs.add(m.group(1).replace("_", "").toLowerCase(java.util.Locale.ROOT));
            refs.remove("main");
            if (refs.isEmpty() || !fillerKeys.containsAll(refs)) return Set.of();
            redo.addAll(refs);
        }
        return redo;
    }

    Translated translateOutput(DevDraftDto java, SourceLanguage target, String feedback, OutputMainService mains, OutputRetry retry) {
        String label = LanguageRuleService.label(target);
        CommandListDto list = withDateHeaderForJavaDates(outputCommands(java.commandList()), java);
        String system = OUTPUT_SYSTEM.formatted(label, target == SourceLanguage.PYTHON ? PYTHON_OUTPUT_RULES : CPP_OUTPUT_RULES, OUTPUT_RULES_TABLE);
        List<DevDraftDto.FileDraft> fillers = fillerFiles(java);
        retry.fillerKeys = new HashSet<>(fillers.stream().map(f -> fileKey(f.path())).toList());
        Set<String> redo = retry.last == null ? Set.of() : fillersToRedo(feedback, retry.fillerKeys);
        if (!redo.isEmpty()) return retryFillers(java, target, feedback, mains, retry, fillers, redo, list, system);
        java.util.Set<String> fillerPaths = new HashSet<>();
        fillers.forEach(f -> fillerPaths.add(f.path()));
        long started = System.nanoTime();
        TaskGenAiService.Output<OutputTranslationDto> out = call(target, system, outputInput(java, list, target, fillerPaths, feedback), OutputTranslationDto.class);
        long inTokens = out.inputTokens(), outTokens = out.outputTokens();
        // 14차 freight C++: 핵심 클래스 호출이 {"files":[{"path":"x","content":""}],"solution":[]} 만 두 번 줬는데 필러만 확인해서 컴파일 실패까지 몰랐다.
        // Java 핵심 클래스와 정답 파일마다 번역이 있어야 하고, 모자라면 핵심 호출만 한 번 더 한다
        List<DevDraftDto.FileDraft> coreFiles = coreFiles(java, fillerPaths), solutionFiles = solutionFiles(java);
        if (!missingCore(coreFiles, solutionFiles, out.value()).isEmpty()) {
            TaskGenAiService.Output<OutputTranslationDto> again = call(target, system, outputInput(java, list, target, fillerPaths, feedback)
                    + "\n\n앞서 옮긴 결과에서 아래 파일의 번역이 빠졌거나 내용이 비어 있었습니다. files 와 solution 의 모든 파일에 path 와 content 를 채워 전부 옮기세요: " + missingCore(coreFiles, solutionFiles, out.value()), OutputTranslationDto.class);
            inTokens += again.inputTokens();
            outTokens += again.outputTokens();
            out = again;
            List<String> left = missingCore(coreFiles, solutionFiles, out.value());
            if (!left.isEmpty()) throw new IllegalStateException("번역한 핵심 클래스나 정답 파일이 Java 와 맞지 않습니다(다시 옮겨도 빠짐): " + left);
        }
        OutputTranslationDto result = out.value();
        if (!fillers.isEmpty()) {
            String fillerSystem = system + "\n이번 입력은 다른 파일이 쓰지 않는 독립된 클래스들입니다. files 에 이 파일들만 옮기고, solution 은 빈 목록으로 둡니다.";
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("language", label);
            m.put("files", fillers);
            TaskGenAiService.Output<OutputTranslationDto> f = call(target, fillerSystem, "아래 Java 클래스들을 " + label + " 로 옮겨 주세요(독립된 파일).\n" + StageCallService.json(m)
                    + dateHeaderNote(list, target), OutputTranslationDto.class);
            List<DevDraftDto.FileDraft> files = new ArrayList<>(nz(result.files()));
            files.addAll(nz(f.value().files()));
            inTokens += f.inputTokens();
            outTokens += f.outputTokens();
            // 13차 souvenir C++: 필러 호출이 경로와 내용이 빈 파일 하나만 줬는데 통과했다. Java 필러마다 번역이 있어야 하고, 모자라면 모자란 필러만 한 번 더 옮긴다
            List<DevDraftDto.FileDraft> missing = missingFillers(fillers, files);
            if (!missing.isEmpty()) {
                Map<String, Object> again = new LinkedHashMap<>();
                again.put("language", label);
                again.put("files", missing);
                TaskGenAiService.Output<OutputTranslationDto> r = call(target, fillerSystem, "아래 Java 클래스들을 " + label + " 로 옮겨 주세요(독립된 파일). 앞서 이 파일들의 번역이 빠졌거나 비어 있었습니다. 파일마다 path 와 content 를 채워 모두 옮기세요.\n"
                        + StageCallService.json(again) + dateHeaderNote(list, target), OutputTranslationDto.class);
                files.addAll(nz(r.value().files()));
                inTokens += r.inputTokens();
                outTokens += r.outputTokens();
                missing = missingFillers(fillers, files);
                if (!missing.isEmpty()) {
                    throw new IllegalStateException("번역한 필러 파일이 Java 필러와 맞지 않습니다(다시 옮겨도 빠짐): " + missing.stream().map(DevDraftDto.FileDraft::path).toList());
                }
            }
            result = new OutputTranslationDto(files, result.solution());
        }
        long seconds = Math.round((System.nanoTime() - started) / 1e9);
        StageUsageDto usage = new StageUsageDto("TRANSLATE_" + target.name(), cfg.model(), cfg.effort(), inTokens, outTokens, seconds);
        retry.last = result;
        retry.narrowed = Set.of();
        retry.simplified = false;
        return new Translated(assembleOutput(java, result, target, list, mains), usage);
    }

    /** 필러가 아닌 Java 핵심 클래스 파일(Main 과 날짜 헤더처럼 서버가 만드는 파일 제외) */
    static List<DevDraftDto.FileDraft> coreFiles(DevDraftDto java, Set<String> fillerPaths) {
        return nz(java.files()).stream().filter(f -> f != null && f.path() != null && f.path().startsWith("src/") && SourceLanguage.isAnySource(f.path())
                && !com.pair.infra.sandbox.OutputCases.isFixed(f.path()) && !fillerPaths.contains(f.path())).toList();
    }

    static List<DevDraftDto.FileDraft> solutionFiles(DevDraftDto java) {
        return nz(java.solution()).stream().filter(f -> f != null && f.path() != null && SourceLanguage.isAnySource(f.path())).toList();
    }

    /**
     * 번역 결과에 핵심 클래스나 정답 번역이 하나도 없을 때(경로 한 글자에 내용이 빈 껍데기만 온 경우) 그 Java 경로들(있으면 빈 목록).
     * 클래스를 합치거나 나누는 정상 번역은 막지 않으려고 하나라도 내용이 있으면 통과시킨다
     */
    static List<String> missingCore(List<DevDraftDto.FileDraft> core, List<DevDraftDto.FileDraft> solution, OutputTranslationDto t) {
        List<String> out = new ArrayList<>();
        if (!core.isEmpty() && !hasContent(t.files())) core.forEach(f -> out.add(f.path()));
        if (!solution.isEmpty() && !hasContent(t.solution())) solution.forEach(f -> out.add("정답 " + f.path()));
        return out;
    }

    private static boolean hasContent(List<DevDraftDto.FileDraft> files) {
        return nz(files).stream().anyMatch(f -> f != null && f.path() != null && !f.path().isBlank() && f.content() != null && !f.content().isBlank());
    }

    /** Java 필러 중 번역 파일(경로와 내용이 비지 않은 것, fileKey 로 짝 맞춤)이 없는 것 */
    static List<DevDraftDto.FileDraft> missingFillers(List<DevDraftDto.FileDraft> fillers, List<DevDraftDto.FileDraft> translated) {
        Set<String> have = new HashSet<>();
        for (DevDraftDto.FileDraft t : nz(translated)) {
            if (t != null && t.path() != null && !t.path().isBlank() && t.content() != null && !t.content().isBlank()) have.add(fileKey(t.path()));
        }
        return fillers.stream().filter(f -> !have.contains(fileKey(f.path()))).toList();
    }

    /** 컴파일 오류가 가리킨 필러만 다시 옮기고, 나머지(핵심 클래스·정답·다른 필러)는 앞 번역을 그대로 쓴다. 같은 필러를 또 고치는 거면 더 단순하게 옮기게 한다 */
    private Translated retryFillers(DevDraftDto java, SourceLanguage target, String feedback, OutputMainService mains, OutputRetry retry,
            List<DevDraftDto.FileDraft> fillers, Set<String> redo, CommandListDto list, String system) {
        String label = LanguageRuleService.label(target);
        long started = System.nanoTime();
        boolean simpler = redo.equals(retry.narrowed);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("language", label);
        m.put("files", fillers.stream().filter(f -> redo.contains(fileKey(f.path()))).toList());
        StringBuilder in = new StringBuilder("아래 Java 클래스들을 ").append(label).append(" 로 옮겨 주세요(독립된 파일).\n").append(StageCallService.json(m)).append(dateHeaderNote(list, target));
        in.append("\n\n앞서 옮긴 결과에서 이 파일들이 컴파일되지 않았습니다. 오류가 가리킨 이 파일들만 다시 옮깁니다(다른 파일은 그대로 둡니다). 오류:\n").append(feedback);
        if (simpler) {
            in.append("\n\n같은 오류가 되풀이됐습니다. 이번에는 더 단순하게 옮겨 주세요: 쓰는 표준 라이브러리 기능을 줄이고, 오버로드·템플릿·람다·멤버와 같은 이름의 표준 함수 호출을 피하고, ")
                    .append("멤버 이름이 표준 함수와 겹치면 다른 이름으로 바꾸고, 공개 메서드의 시그니처는 헤더와 구현이 글자 그대로 같게 하세요.");
        }
        String fillerSystem = system + "\n이번 입력은 다른 파일이 쓰지 않는 독립된 클래스들입니다. files 에 이 파일들만 옮기고, solution 은 빈 목록으로 둡니다.";
        TaskGenAiService.Output<OutputTranslationDto> f = call(target, fillerSystem, in.toString(), OutputTranslationDto.class);
        List<DevDraftDto.FileDraft> files = new ArrayList<>(nz(retry.last.files()).stream().filter(x -> x != null && x.path() != null && !redo.contains(fileKey(x.path()))).toList());
        files.addAll(nz(f.value().files()));
        OutputTranslationDto result = new OutputTranslationDto(files, retry.last.solution());
        retry.last = result;
        retry.narrowed = redo;
        retry.simplified = retry.simplified || simpler;
        long seconds = Math.round((System.nanoTime() - started) / 1e9);
        StageUsageDto usage = new StageUsageDto("TRANSLATE_" + target.name(), cfg.model(), cfg.effort(), f.inputTokens(), f.outputTokens(), seconds);
        return new Translated(assembleOutput(java, result, target, list, mains), usage);
    }

    /** 출력 비교형 언어별 규칙 표: 테스트 줄 대신 서버가 만드는 Main 줄, 예외는 아직 만들지 않은 기능의 틀만 */
    static final String OUTPUT_RULES_TABLE = outputRulesTable();

    private static String outputRulesTable() {
        String testRow = "| 테스트 | test/<pkg>/XTest.java | test/<pkg>/test_x.py | test/<pkg>/x_test.cpp |";
        String exceptionRow = "| 예외 | 쓰지 않음 | 쓰지 않음 | 쓰지 않음 |";
        if (!LanguageRuleService.RULES_TABLE.contains(testRow) || !LanguageRuleService.RULES_TABLE.contains(exceptionRow)) {
            throw new IllegalStateException("언어별 규칙 표의 테스트·예외 줄이 바뀌었습니다. TranslationService.outputRulesTable 을 맞추세요");
        }
        return LanguageRuleService.RULES_TABLE
                .replace(testRow, "| Main | src/Main.java (서버가 만듦) | src/main.py (서버가 만듦) | src/main.cpp (서버가 만듦) |")
                .replace(exceptionRow, "| 예외 | 아직 만들지 않은 기능의 틀만 | 같음(NotImplementedError) | 같음(logic_error) |");
    }

    /** Python 모듈·C++ 헤더 경로를 Java 패키지에서 정한 명령 목록(비어 있으면 패키지.snake_case 이름, 패키지/snake_case.h) */
    static CommandListDto outputCommands(CommandListDto l) {
        String pkg = l.javaImport() != null && l.javaImport().contains(".") ? l.javaImport().substring(0, l.javaImport().lastIndexOf('.')) : null;
        String snake = OutputMainService.snake(l.className());
        String module = l.pythonModule() != null ? l.pythonModule() : pkg == null ? snake : pkg + "." + snake;
        String header = l.cppHeader() != null ? l.cppHeader() : (pkg == null ? "" : pkg.replace('.', '/') + "/") + snake + ".h";
        return new CommandListDto(l.className(), l.javaImport(), module, header, l.cppDateHeader(), l.cppDateType(), l.cppDateTimeType(), l.constructorArgs(), l.commands());
    }

    private static final Pattern JAVA_TIME = Pattern.compile("\\bjava\\.time\\.|\\bLocalDate(Time)?\\b");

    /**
     * 명령 인자에는 날짜가 없어도 클래스(핵심이든 관련 적은 자료든)가 java.time 날짜를 쓰면 C++ 날짜 헤더가 필요하다. 헤더 경로가 비어 있으면 패키지 폴더의 date.h 로 정한다
     * (서버가 그 파일을 만들고 번역 모델에게도 그 경로를 알려 준다. 안 그러면 모델이 없는 "date.h" 를 include 한다)
     */
    static CommandListDto withDateHeaderForJavaDates(CommandListDto l, DevDraftDto java) {
        if (l.cppDateHeader() != null || l.javaImport() == null || !l.javaImport().contains(".")) return l;
        boolean javaDates = Stream.concat(nz(java.files()).stream(), nz(java.solution()).stream())
                .anyMatch(f -> f != null && f.content() != null && f.path() != null && f.path().endsWith(".java") && JAVA_TIME.matcher(f.content()).find());
        if (!javaDates) return l;
        String header = l.javaImport().substring(0, l.javaImport().lastIndexOf('.')).replace('.', '/') + "/date.h";
        return new CommandListDto(l.className(), l.javaImport(), l.pythonModule(), l.cppHeader(), header, l.cppDateType(), l.cppDateTimeType(), l.constructorArgs(), l.commands());
    }

    /** C++ 번역 입력 끝에 붙이는 날짜 헤더 안내(독립 파일 호출에도 경로를 알려 준다). 헤더가 없거나 Python 이면 빈 글 */
    static String dateHeaderNote(CommandListDto list, SourceLanguage target) {
        if (target != SourceLanguage.CPP || list.cppDateHeader() == null) return "";
        String date = list.cppDateType() == null ? "Date" : list.cppDateType();
        String dateTime = list.cppDateTimeType() == null ? "DateTime" : list.cppDateTimeType();
        return "\n\n[날짜 헤더] 서버가 src/" + list.cppDateHeader() + " 를 만들어 넣습니다(만들지 않습니다). LocalDate 는 struct " + date + "{int y; int m; int d;}, LocalDateTime 은 struct "
                + dateTime + "{int y; int m; int d; int h; int min;} 로 옮기고, 날짜를 쓰는 파일은 정확히 #include \"" + list.cppDateHeader() + "\" 만 씁니다(\"date.h\" 처럼 줄여 쓰지 않습니다).";
    }

    /** 번역 입력: Java 클래스(Main 과 관련 적은 자료 제외), 정답, Main 이 부르는 모양, 앞 시도의 실패 */
    static String outputInput(DevDraftDto java, CommandListDto list, SourceLanguage target, java.util.Set<String> fillerPaths, String feedback) {
        String label = LanguageRuleService.label(target);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("language", label);
        m.put("files", nz(java.files()).stream().filter(f -> f != null && f.path() != null && f.path().startsWith("src/") && SourceLanguage.isAnySource(f.path())
                && !com.pair.infra.sandbox.OutputCases.isFixed(f.path()) && !fillerPaths.contains(f.path())).toList());
        m.put("solution", nz(java.solution()));
        StringBuilder sb = new StringBuilder("아래 Java 과제 클래스를 ").append(label).append(" 로 옮겨 주세요.\n").append(StageCallService.json(m));
        sb.append("\n\n[Main 이 부르는 모양]\n").append(callShape(list, target));
        if (feedback != null && !feedback.isBlank()) {
            sb.append("\n\n앞서 옮긴 결과는 아래 검사를 통과하지 못했습니다(어느 사례 몇째 줄에서 출력이 달랐는지 적혀 있습니다). 이 문제를 고쳐 처음부터 다시 옮겨 주세요.\n").append(feedback);
        }
        return sb.toString();
    }

    /** 그 언어 Main 이 만드는 객체와 부르는 메서드(경로, 이름, 인자 타입, 출력 변환) */
    static String callShape(CommandListDto list, SourceLanguage target) {
        boolean py = target == SourceLanguage.PYTHON;
        StringBuilder sb = new StringBuilder();
        if (py) sb.append("- 파일: src/").append(list.pythonModule().replace('.', '/')).append(".py, Main 은 from ").append(list.pythonModule()).append(" import ").append(list.className()).append(" 로 가져옵니다\n");
        else {
            sb.append("- 파일: src/").append(list.cppHeader()).append(" (Main 이 #include \"").append(list.cppHeader()).append("\"), 클래스 ").append(list.className()).append(" 는 namespace 없이 전역\n");
            if (list.cppDateHeader() != null) {
                sb.append("- 날짜 헤더(서버가 만듦, 만들지 않음): src/").append(list.cppDateHeader()).append(", struct ").append(list.cppDateType() == null ? "Date" : list.cppDateType()).append("{int y; int m; int d;}, struct ")
                        .append(list.cppDateTimeType() == null ? "DateTime" : list.cppDateTimeType()).append("{int y; int m; int d; int h; int min;} (멤버 순서 그대로)\n");
            }
        }
        sb.append("- 객체: ").append(list.className()).append("(").append(String.join(", ", nz(list.constructorArgs()).stream().map(a -> argType(a.type(), py)).toList())).append(") 를 한 번 만듭니다\n");
        for (var c : nz(list.commands())) {
            String name = py ? OutputMainService.snake(c.method()) : c.method();
            sb.append("- 명령 ").append(c.name()).append(": ").append(name).append("(").append(String.join(", ", c.args().stream().map(a -> argType(a, py)).toList())).append(")");
            sb.append(c.kind() == CommandListDto.Kind.ACTION ? ", 반환값을 쓰지 않음" : " → " + returnType(c.output(), py)).append('\n');
        }
        return sb.toString();
    }

    private static String argType(CommandListDto.ArgType a, boolean py) {
        return switch (a) {
            case INT -> py ? "int" : "long long";
            case STRING -> py ? "str" : "std::string";
            case DATE -> py ? "datetime.date" : "Date 구조체";
            case DATETIME -> py ? "datetime.datetime" : "DateTime 구조체";
            case BOOL -> "bool";
        };
    }

    private static String returnType(CommandListDto.Output o, boolean py) {
        return switch (o) {
            case INT -> py ? "int" : "long long";
            case BOOL -> "bool";
            case STRING -> py ? "str" : "std::string";
            case LIST -> py ? "list (원소는 int 또는 str, Java 와 같은 순서)" : "std::vector (원소는 long long 또는 std::string, Java 와 같은 순서)";
            case NONE -> "반환값을 쓰지 않음";
        };
    }

    /**
     * 출력 비교형 언어판 초안: 번역한 클래스 + 그 언어 Main(읽기 전용) + Java 의 코드 아닌 파일(NOTES, 공개 사례, my_1.in) 그대로,
     * 숨은 사례·글·숨은 결함은 Java 것. 요구사항 끝의 입출력 형식 줄은 그 언어 메서드 이름으로 바꾼다
     */
    static DevDraftDto assembleOutput(DevDraftDto java, OutputTranslationDto t, SourceLanguage target, CommandListDto list, OutputMainService mains) {
        List<DevDraftDto.FileDraft> files = distinctByPath(nz(t.files()).stream().filter(f -> f != null && f.path() != null && !f.path().isBlank() && f.content() != null
                && (!f.content().isBlank() || f.path().endsWith("__init__.py")) // 14차 library C++: 빈 응답이 남긴 내용 없는 껍데기 파일(unused)을 저장하지 않는다
                && !com.pair.infra.sandbox.OutputCases.isFixed(f.path())).toList());
        List<DevDraftDto.FileDraft> solution = distinctByPath(nz(t.solution()).stream().filter(f -> f != null).toList());
        if (target == SourceLanguage.CPP) { // 날짜 헤더는 서버가 만들고(모델이 낸 같은 경로 파일은 버림), 파일 이름 규칙을 하나로(필요한 파일만 다른 이름꼴이면 이름으로 드러난다)와 날짜 헤더 include 를 코드가 맞춘다
            List<List<DevDraftDto.FileDraft>> withDate = CppNameService.withServerDateHeader(files, solution, list);
            List<List<DevDraftDto.FileDraft>> fixed = CppNameService.fixed(withDate.get(0), withDate.get(1), list);
            files = new ArrayList<>(fixed.get(0));
            solution = fixed.get(1);
        }
        files.add(target == SourceLanguage.PYTHON ? new DevDraftDto.FileDraft("src/main.py", mains.pythonMain(list)) : new DevDraftDto.FileDraft("src/main.cpp", mains.cppMain(list)));
        nz(java.files()).stream().filter(f -> f != null && f.path() != null && !SourceLanguage.isAnySource(f.path())).forEach(files::add);
        files = distinctByPath(files);
        DevDraftDto assembled = new DevDraftDto(java.title(), java.summary(), java.code(), java.category(), java.description(), ioLines(java.requirements(), list, target, files), java.answer(),
                files, java.hiddenTests(), solution, java.difficulty(), java.competencies(), java.trapKeywords(),
                List.of(), java.taskFollowUp(), List.of(), java.judgmentPoints(), java.hiddenFlaws());
        return VariantTextService.localize(assembled, target).withOutputFields(list, java.cases());
    }

    /** 요구사항 끝 입출력 형식 줄("입력 형식:" 부터)의 `method(` 를 그 언어 Main 이 부르는 이름으로(Python snake_case) */
    static List<String> ioLines(List<String> requirements, CommandListDto list, SourceLanguage target, List<DevDraftDto.FileDraft> files) {
        if (requirements == null || target == SourceLanguage.JAVA) return requirements;
        List<VariantTextService.Decl> decls = VariantTextService.declarations(files, target);
        List<String> out = new ArrayList<>();
        boolean io = false;
        for (String r : requirements) {
            if (r != null && r.startsWith("입력 형식:")) io = true;
            String line = r;
            if (io && line != null) {
                line = commandLineParams(line, decls);
                if (target == SourceLanguage.PYTHON) for (var c : nz(list.commands())) line = line.replace("`" + c.method() + "(", "`" + OutputMainService.snake(c.method()) + "(");
            }
            out.add(line);
        }
        return out;
    }

    private static final java.util.regex.Pattern COMMAND_LINE = java.util.regex.Pattern.compile("^(- `[A-Z][A-Z0-9_]*)((?: [^`]+)?)(`: `)(\\w+)\\(([^)]*)\\)(`.*)$", java.util.regex.Pattern.DOTALL);

    /**
     * 명령 줄("- `ADD receiptId amount`: `recordOrder(receiptId, amount)` 을 부릅니다 …")의 인자 이름을 그 언어판 선언의 인자 이름으로 바꾼다
     * (Python 은 receipt_id). 선언을 못 찾거나 인자 수가 다르면 그대로 둔다
     */
    static String commandLineParams(String line, List<VariantTextService.Decl> decls) {
        var m = COMMAND_LINE.matcher(line);
        if (!m.matches()) return line;
        String method = m.group(4).replace("_", "").toLowerCase(java.util.Locale.ROOT);
        List<String> javaNames = m.group(5).isBlank() ? List.of() : java.util.Arrays.stream(m.group(5).split(",")).map(String::strip).toList();
        var decl = decls.stream().filter(d -> d.name().replace("_", "").toLowerCase(java.util.Locale.ROOT).equals(method) && d.paramNames().size() == javaNames.size()).findFirst().orElse(null);
        if (decl == null || javaNames.isEmpty()) return line;
        List<String> usage = m.group(2).isBlank() ? new ArrayList<>() : new ArrayList<>(java.util.Arrays.asList(m.group(2).strip().split(" ")));
        for (int i = 0; i < javaNames.size() && i < usage.size(); i++) if (usage.get(i).equals(javaNames.get(i))) usage.set(i, decl.paramNames().get(i));
        return m.group(1) + (usage.isEmpty() ? "" : " " + String.join(" ", usage)) + m.group(3) + m.group(4) + "(" + String.join(", ", decl.paramNames()) + ")" + m.group(6);
    }

    /**
     * 같은 경로 파일이 둘이면 뒤의 것 하나만 남긴다(처음 나온 자리). 핵심 호출과 필러 호출 결과를 합칠 때 같은 파일(예: 날짜 헤더)을 둘 다 만들면
     * 저장(task_files 경로 유니크)에서 터진다
     */
    static List<DevDraftDto.FileDraft> distinctByPath(List<DevDraftDto.FileDraft> files) {
        Map<String, DevDraftDto.FileDraft> byPath = new LinkedHashMap<>();
        List<DevDraftDto.FileDraft> out = new ArrayList<>();
        for (DevDraftDto.FileDraft f : nz(files)) {
            if (f == null || f.path() == null) {
                if (f != null) out.add(f);
                continue;
            }
            byPath.put(f.path(), f);
        }
        out.addAll(byPath.values());
        return out;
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
        files = distinctByPath(files);
        List<DevDraftDto.FileDraft> hidden = distinctByPath(nz(t.hiddenTests()).stream().filter(f -> f != null).toList());
        List<DevDraftDto.AltSolution> alts = keepNotes(nz(java.altSolutions()), nz(t.altSolutions()));
        List<DevDraftDto.WrongFix> wrongs = keepReasons(nz(java.wrongFixes()), nz(t.wrongFixes()));
        DevDraftDto assembled = new DevDraftDto(java.title(), java.summary(), java.code(), java.category(), java.description(), java.requirements(), java.answer(),
                files, hidden, distinctByPath(nz(t.solution()).stream().filter(f -> f != null).toList()), java.difficulty(), java.competencies(), java.trapKeywords(),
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
