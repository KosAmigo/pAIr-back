package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 정답 쪽이 설계도의 사례 목록(cases)만 구현했는지(M2). 설계도가 숨은 테스트·문항이 확인할 사례와 그 근거(자료의 사실·예)를 정해 두므로,
 * 목록에 없는 테스트 메서드나 문항은 자료에 근거가 없는 동작을 요구하는 것이다(예: 자료에 없는 upcoming(0)==[]).
 * 한 메서드 안의 단정이 근거가 있는지는 관문의 "테스트 근거" 점검이 본다. BIZ 는 문항 글 단계의 BizQuestionService.check 가 같은 일을 한다.
 */
final class CaseCheckService {

    private CaseCheckService() {}

    /** DEV: 숨은 테스트 @Test 메서드 이름들이 사례 name 들과 같아야 한다 */
    static GenCheckResultDto dev(BlueprintDto b, List<DevDraftDto.FileDraft> hiddenTests) {
        Set<String> want = new LinkedHashSet<>(b.cases().stream().map(BlueprintDto.Case::name).toList());
        Set<String> have = new LinkedHashSet<>(GenTextService.testNames(hiddenTests));
        List<String> missing = want.stream().filter(n -> !have.contains(n)).toList();
        List<String> extra = have.stream().filter(n -> !want.contains(n)).toList();
        return result(missing, extra);
    }

    private static final java.util.regex.Pattern ADDED = java.util.regex.Pattern.compile("^\\s*추가\\s*:\\s*(?:[A-Za-z_][A-Za-z0-9_<>\\[\\]]*\\.)?([A-Za-z_]\\w*)\\s*\\(");

    /** DEV: 설계도 api 에서 "추가:" 로 적은 메서드를 숨은 테스트가 한 번 이상 호출해야 한다(안 부르면 추가 기능을 구현했는지 검증되지 않는다) */
    @SuppressWarnings("ConstantValue") // 모델 JSON 배열에 null 원소가 올 수 있어 남긴다
    static GenCheckResultDto addedCalled(BlueprintDto b, List<DevDraftDto.FileDraft> hiddenTests) {
        StringBuilder src = new StringBuilder();
        for (var f : hiddenTests == null ? List.<DevDraftDto.FileDraft>of() : hiddenTests) if (f != null && f.content() != null) src.append(f.content()).append('\n');
        List<String> notCalled = new ArrayList<>();
        for (String api : b.api()) {
            var m = ADDED.matcher(api);
            if (!m.find()) continue;
            String name = m.group(1);
            if (!java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(name) + "\\s*\\(").matcher(src).find()) notCalled.add(name + "()");
        }
        if (notCalled.isEmpty()) return new GenCheckResultDto(TaskPipelineService.ADDED_CALLED_CHECK, true, "추가하는 메서드를 숨은 테스트가 모두 호출합니다.");
        return new GenCheckResultDto(TaskPipelineService.ADDED_CALLED_CHECK, false, "숨은 테스트가 호출하지 않는 추가 메서드: " + notCalled
                + ". 응시자가 새로 만드는 메서드를 숨은 테스트가 직접 호출해 단정해야 구현 여부를 가릴 수 있습니다(설계도 사례의 기대 결과로).");
    }

    /** DEV: 설계도 "추가:" 메서드가 모두 시작 코드에 설계도 시그니처 그대로 틀(UnsupportedOperationException)로 있어야 한다(없으면 숨은 테스트가 컴파일되지 않는다) */
    static GenCheckResultDto stubs(BlueprintDto b, List<DevDraftDto.FileDraft> code) {
        List<String> bad = new ArrayList<>();
        for (String api : b.api()) {
            String p = FeatureCheckService.stubProblem(api, code);
            if (p != null) bad.add(p);
        }
        if (bad.isEmpty()) return new GenCheckResultDto(TaskPipelineService.STUB_CHECK, true, "추가하는 메서드가 모두 시작 코드에 틀로 있습니다.");
        return new GenCheckResultDto(TaskPipelineService.STUB_CHECK, false, "시작 코드의 '추가:' 메서드 문제: " + String.join(" / ", bad)
                + ". 설계도 시그니처 그대로 선언하고 본문은 throw new UnsupportedOperationException(\"TODO\"); 한 줄로 둡니다.");
    }

    private static final String TRAP_DATA_NAME = "추가 메서드 테스트가 함정 데이터를 지남";
    private static final String NOTES_ONLY_NAME = "숨은 테스트 입력 형식이 요구사항·코드에도 있음";

    /** 설계도 결함(flaws)이 가리키는 사례 이름들(잡는 사례·구분하는 사례) */
    static Set<String> flawCaseNames(BlueprintDto b) {
        Set<String> names = new LinkedHashSet<>();
        for (var f : b.flaws() == null ? List.<BlueprintDto.Flaw>of() : b.flaws()) {
            if (f.caughtBy() != null) names.add(f.caughtBy().strip());
            if (f.separatedBy() != null) names.add(f.separatedBy().strip());
        }
        return names;
    }

    /**
     * 추가 메서드마다 예시를 되풀이하지 않는 사례 중 하나는 결함 사례가 쓰는 입력(따옴표 값·숫자, 예시에는 없는 것)을 지나야 한다.
     * 경고만(2026-12-01 g33: 새 함수 테스트가 기본값(회원 0%, 포장비 0)만 써서 정책은 고쳐도 새 함수는 대충 짜도 통과). 예시만 되풀이하는 경우는 설계도 형식 검사가 실패로 막는다
     */
    static GenCheckResultDto addedTraps(BlueprintDto b) {
        Set<String> exampleLits = new LinkedHashSet<>();
        for (var e : b.examples() == null ? List.<BlueprintDto.Example>of() : b.examples()) if (e.input() != null) exampleLits.addAll(DevBlueprintService.literals(e.input()));
        Set<String> flawCases = flawCaseNames(b);
        Set<String> trapLits = new LinkedHashSet<>();
        for (var c : b.cases()) {
            if (c.name() == null || !flawCases.contains(c.name().strip()) || c.situation() == null) continue;
            for (String l : DevBlueprintService.literals(c.situation())) if (l.replaceAll("[^\\p{L}\\p{N}]", "").length() >= 2 && !exampleLits.contains(l)) trapLits.add(l);
        }
        if (trapLits.isEmpty()) return new GenCheckResultDto(TRAP_DATA_NAME, true, "확인할 함정 입력이 없어 보지 않았습니다.", GenCheckResultDto.WARN);
        List<String> bad = new ArrayList<>();
        for (String api : b.api()) {
            var m = ADDED.matcher(api);
            if (!m.find()) continue;
            String name = m.group(1);
            var call = java.util.regex.Pattern.compile("(?<!\\w)" + java.util.regex.Pattern.quote(name) + "\\s*\\(");
            boolean through = false;
            for (var c : b.cases()) {
                if (c.situation() == null || !call.matcher(c.situation()).find()) continue;
                String t = GenTextService.norm(c.situation());
                if (trapLits.stream().anyMatch(l -> t.contains(GenTextService.norm(l)))) through = true;
            }
            if (!through) bad.add(name + "()");
        }
        return bad.isEmpty() ? new GenCheckResultDto(TRAP_DATA_NAME, true, "추가 메서드의 숨은 테스트가 함정 입력을 지납니다.", GenCheckResultDto.WARN)
                : new GenCheckResultDto(TRAP_DATA_NAME, false, "함정 입력(" + trapLits.stream().limit(4).toList() + " 같은 값)을 지나는 숨은 테스트가 없는 추가 메서드: " + bad
                        + ". 새 함수 테스트가 기본값만 쓰면 정책은 고치고 새 함수는 대충 짜도 통과합니다.", GenCheckResultDto.WARN).withStages("BLUEPRINT");
    }

    private static final java.util.regex.Pattern STRING_LITERAL = java.util.regex.Pattern.compile("\"([^\"\\n]{2,20})\"");

    /**
     * 숨은 테스트가 쓰는 문자열 입력(숫자가 든 것, 예: "10%") 중 NOTES 에만 있고 요구사항·설명·시작 코드에는 없는 것이 있으면 경고
     * (2026-12-01 g33 workshop: 입력 형식 "10%" 가 NOTES 에만 있어 요구사항만 읽으면 형식을 알 수 없다). 낮은 우선순위라 경고만
     */
    @SuppressWarnings("ConstantValue") // 모델 JSON 배열에 null 원소가 올 수 있어 남긴다
    static GenCheckResultDto notesOnlyFormats(List<DevDraftDto.FileDraft> hiddenTests, String notes, String visibleOther) {
        if (notes == null || notes.isBlank()) return new GenCheckResultDto(NOTES_ONLY_NAME, true, "NOTES 가 없습니다.", GenCheckResultDto.WARN);
        Set<String> hits = new LinkedHashSet<>();
        for (var f : hiddenTests == null ? List.<DevDraftDto.FileDraft>of() : hiddenTests) {
            if (f == null || f.content() == null) continue;
            var m = STRING_LITERAL.matcher(f.content());
            while (m.find()) {
                String lit = m.group(1);
                if (!lit.matches(".*\\d.*") || lit.matches("\\d+")) continue;
                if (notes.contains(lit) && !visibleOther.contains(lit)) hits.add(lit);
            }
        }
        return hits.isEmpty() ? new GenCheckResultDto(NOTES_ONLY_NAME, true, "숨은 테스트 입력 형식이 NOTES 에만 있지 않습니다.", GenCheckResultDto.WARN)
                : new GenCheckResultDto(NOTES_ONLY_NAME, false, "숨은 테스트가 쓰는 입력 형식이 NOTES 에만 있습니다: " + hits.stream().limit(4).toList()
                        + ". 요구사항 예시나 시작 코드에도 그 형식이 보여야 요구사항만 읽는 응시자가 입력을 알 수 있습니다.", GenCheckResultDto.WARN);
    }

    private static GenCheckResultDto result(List<String> missing, List<String> extra) {
        if (missing.isEmpty() && extra.isEmpty()) return new GenCheckResultDto(TaskPipelineService.CASES_CHECK, true, "숨은 테스트 메서드이 설계도 사례와 같습니다.");
        List<String> parts = new ArrayList<>();
        if (!missing.isEmpty()) parts.add("설계도 사례에 있는데 없음: " + missing);
        if (!extra.isEmpty()) parts.add("설계도 사례에 없는데 있음(자료에 근거 없는 동작): " + extra);
        return new GenCheckResultDto(TaskPipelineService.CASES_CHECK, false, "숨은 테스트 메서드 확인: " + String.join(" / ", parts) + ". 설계도의 사례(cases)만 구현하세요.");
    }
}
