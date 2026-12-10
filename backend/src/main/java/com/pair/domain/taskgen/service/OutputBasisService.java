package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BasisPickDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 출력 비교형 근거 고르기(규칙 좋은_과제_기준.md M2의 근거 사슬): 사례 입력과 실제 기대 출력이 나온 뒤에, 설계도 사실 목록에서 사례마다 근거 사실을 번호로 고른다.
 * 설계도가 사례 입력과 출력을 모르는 채 미리 정한 근거를 쓰면 실제 출력과 어긋나 근거 점검(BACKING)이 걸린다.
 * 문장은 모델이 쓰지 않고 고른 번호의 사실 문장을 그대로 쓴다(글에 있는 문장 그대로여야 하는 M4)
 */
final class OutputBasisService {

    /** 호출 기록 이름(CASES:BASIS) */
    static final String LABEL = "BASIS";

    private OutputBasisService() {}

    /** 근거로 고를 수 있는 사실: 업무 자료(경로가 있는 곳)에 적힌 기록. 설명(description)의 사실은 응시자가 이미 읽는 글이라 숨은 사례의 근거가 아니다 */
    static List<BlueprintDto.Fact> pool(List<BlueprintDto.Fact> facts) {
        List<BlueprintDto.Fact> out = new ArrayList<>();
        for (var f : facts == null ? List.<BlueprintDto.Fact>of() : facts) {
            if (f != null && f.text() != null && !f.text().isBlank() && f.place() != null && !"description".equals(f.place())) out.add(f);
        }
        return out;
    }

    /** 모델에게 줄 입력: 명령 목록, 결함(오답 규칙 포함), 번호 붙은 사실, 사례마다 입력과 실제 기대 출력 */
    static String input(CommandListDto commands, List<BlueprintDto.Flaw> flaws, List<BlueprintDto.Fact> pool, List<OutputCaseDto> hidden) {
        StringBuilder sb = new StringBuilder("[명령 목록]\n").append(StageCallService.json(commands));
        sb.append("\n\n[결함(출제자만 아는 정보)]\n");
        for (var f : flaws == null ? List.<BlueprintDto.Flaw>of() : flaws) {
            if (f == null) continue;
            sb.append("- ").append(f.what()).append(" | 흔한 오답 규칙: ").append(f.wrongAnswer()).append(" | 다른 해석: ").append(f.altRule()).append('\n');
        }
        sb.append("\n[사실 목록(번호로 고른다)]\n");
        for (int i = 0; i < pool.size(); i++) sb.append(i + 1).append(". (").append(pool.get(i).place()).append(") ").append(pool.get(i).text()).append('\n');
        sb.append("\n[사례]\n");
        for (var c : hidden) {
            sb.append("사례 ").append(c.name()).append(" | 결함을 겨누는가: ").append(c.targetsFlaw()).append(" | 겨누는 것: ").append(c.target()).append('\n')
                    .append("[입력]\n").append(c.input()).append("\n[기대 출력]\n").append(c.expected()).append('\n');
        }
        return sb.toString();
    }

    /** 고른 번호를 사실 문장으로 바꾼다. 목록 밖 번호는 버리고, 아무것도 못 골랐거나 응답에 없는 사례는 결과에 넣지 않는다(근거 없음) */
    static Map<String, String> basisByCase(BasisPickDto got, List<BlueprintDto.Fact> pool) {
        Map<String, String> out = new LinkedHashMap<>();
        if (got == null || got.cases() == null) return out;
        for (var item : got.cases()) {
            if (item == null || item.name() == null || item.facts() == null) continue;
            List<String> texts = item.facts().stream().filter(Objects::nonNull).filter(n -> n >= 1 && n <= pool.size()).distinct().limit(2)
                    .map(n -> pool.get(n - 1).text()).toList();
            if (!texts.isEmpty()) out.putIfAbsent(item.name().strip(), String.join("\n", texts)); // 한 줄에 사실 하나: 글에 그대로 있는지는 줄마다 본다
        }
        return out;
    }

    /** 사례 목록에 고른 근거를 넣는다(고르지 못한 사례는 설계도가 정한 근거 그대로) */
    static List<OutputCaseDto> withBasis(List<OutputCaseDto> list, Map<String, String> basis) {
        return list.stream().map(c -> basis.containsKey(c.name()) ? new OutputCaseDto(c.name(), c.target(), c.targetsFlaw(), basis.get(c.name()), c.input(), c.expected(), c.plan()) : c).toList();
    }

    /** 근거 고르기 대상: 입력과 실제 기대 출력이 모두 있는 숨은 사례(required, optional) */
    static List<OutputCaseDto> hidden(List<OutputCaseDto> list) {
        return list.stream().filter(c -> !c.sample() && c.input() != null && c.expected() != null).toList();
    }
}
