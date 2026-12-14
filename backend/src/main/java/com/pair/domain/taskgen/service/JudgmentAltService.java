package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.DevDraftDto.AltSolution;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 판단 지점의 다른 선택을 적용한 풀이(note 가 "판단:" 으로 시작하는 altSolutions)로 필수, 공개 사례가 정답과 같은 출력을 내는지 코드로 본다.
 * 응시자는 판단 지점에서 어느 선택이든 고를 수 있으므로 required, sample 은 어느 선택이든 같은 출력이어야 한다(M2).
 * 19차 seedling: 합계 동률 사례에서 "나중 품목"을 고른 맞는 풀이가 필수 사례에서 떨어졌는데 마지막 모델 점검에서야 걸렸다.
 * optional 사례는 선택마다 달라도 되므로 보지 않고, 이 풀이들은 저장하는 altSolutions 에도 넣지 않는다(구조가 다른 풀이만 그곳에 남는다)
 */
final class JudgmentAltService {

    static final String NOTE_PREFIX = "판단:";
    static final String CHECK = "판단 지점의 다른 선택에도 필수, 공개 사례 출력이 같음";

    private JudgmentAltService() {}

    static boolean isJudgment(AltSolution a) {
        return a != null && a.note() != null && a.note().strip().startsWith(NOTE_PREFIX);
    }

    static List<AltSolution> judgmentOnly(List<AltSolution> alts) {
        return nz(alts).stream().filter(JudgmentAltService::isJudgment).toList();
    }

    static List<AltSolution> structuralOnly(List<AltSolution> alts) {
        return nz(alts).stream().filter(a -> a != null && !isJudgment(a)).toList();
    }

    /**
     * 다른 선택의 풀이(note)가 정답과 다른 출력을 낸 required, sample 사례 → 다시 쓰라는 안내(optional 은 건너뛴다).
     * base: 정답 출력, alt: 다른 선택 출력(사례 이름 → 출력)
     */
    static Map<String, String> problems(String note, List<OutputCaseDto> cases, Map<String, String> base, Map<String, String> alt) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var c : cases) {
            if (c.sample() || OutputRunService.required(c.name())) {
                if (!base.containsKey(c.name()) || !alt.containsKey(c.name())) continue;
                if (Objects.equals(base.get(c.name()), alt.get(c.name()))) continue;
                out.put(c.name(), "판단 지점에서 고르지 않은 선택을 적용한 맞는 풀이(" + shortNote(note) + ")가 이 사례에서 정답과 다른 출력을 냅니다. 정답 출력: "
                        + oneLine(base.get(c.name())) + " / 그 풀이 출력: " + oneLine(alt.get(c.name()))
                        + ". 판단 지점이 정하는 값(동률, 같은 값, 기본값 등)이 걸려 응시자가 다른 선택을 하면 떨어집니다. 어느 선택을 해도 같은 출력이 나오는 입력으로 다시 쓰세요"
                        + (c.targetsFlaw() ? "(이 사례는 결함도 계속 겨눠야 합니다: 시작 코드와 출력이 달라야 함)" : ""));
            }
        }
        return out;
    }

    /** 사례마다 안내를 모은다(같은 사례가 여러 풀이에서 걸리면 안내를 이어 붙인다) */
    static Map<String, String> merged(List<Map<String, String>> each) {
        Map<String, List<String>> by = new LinkedHashMap<>();
        each.forEach(m -> m.forEach((k, v) -> by.computeIfAbsent(k, x -> new ArrayList<>()).add(v)));
        Map<String, String> out = new LinkedHashMap<>();
        by.forEach((k, v) -> out.put(k, String.join("\n", v)));
        return out;
    }

    private static String shortNote(String note) {
        String n = note == null ? "" : note.strip();
        return n.length() > 80 ? n.substring(0, 80) + "…" : n;
    }

    private static String oneLine(String s) {
        return s == null ? "(없음)" : s.strip().replace("\n", " / ");
    }
}
