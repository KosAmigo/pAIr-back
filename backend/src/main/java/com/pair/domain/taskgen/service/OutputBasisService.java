package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BasisPickDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.ArrayList;
import java.util.Collection;
import java.util.function.Predicate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 출력 비교형 근거 고르기(규칙 좋은_과제_기준.md M2의 근거 사슬): 사례 입력과 실제 기대 출력이 나온 뒤에, 설계도 사실 목록에서 사례마다 근거 사실을 번호로 고른다.
 * 설계도가 사례 입력과 출력을 모르는 채 미리 정한 근거를 쓰면 실제 출력과 어긋나 근거 점검(BACKING)이 걸린다.
 * 문장은 모델이 쓰지 않고 고른 번호의 사실 문장을 그대로 쓴다(글에 있는 문장 그대로여야 하는 M4)
 */
final class OutputBasisService {

    /** 호출 기록 이름(CASES:BASIS) */
    static final String LABEL = "BASIS";

    /** 한도와 같은 값, 0 값을 쓰는 필수 사례는 근거 사실이 그 결과를 말해야 한다(실패하면 사례 단계를 다시 돈다) */
    static final String EDGE_CHECK = "필수 사례의 한도와 같은 값, 0 값은 근거가 결과를 말함";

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

    /**
     * 한도와 같은 값이나 0 값을 쓰는데 고른 사실이 그 결과를 말하지 않는 필수(required) 사례(M1, Q3: 18차 event-freight 의 "한도와 같으면 포함", "0원 업체 포함").
     * 이름 → 다시 쓰라는 안내. optional 사례는 응시자 필수 판정에 쓰이지 않으니 세지 않는다
     */
    static Map<String, String> unstatedEdges(BasisPickDto got, List<OutputCaseDto> hidden, Set<String> limits) {
        return unstatedEdges(got, hidden, limits, c -> v -> false);
    }

    /**
     * zeroMatters: 사례 → (0 을 다른 값으로 바꾼 입력 → 그 입력의 출력이 원래 기대 출력과 같은가). 같으면 그 0 은 결과를 정하지 않으니 세지 않는다.
     * 근거 사실이 빈 사례는 여기서 실패로 세지 않는다(emptyBasisNames 로 BASIS 만 다시 묻고, 그래도 비면 optional 로 내린다)
     */
    static Map<String, String> unstatedEdges(BasisPickDto got, List<OutputCaseDto> hidden, Set<String> limits, java.util.function.Function<OutputCaseDto, Predicate<String>> zeroMatters) {
        Map<String, String> out = new LinkedHashMap<>();
        if (got == null || got.cases() == null) return out;
        for (var item : got.cases()) {
            if (item == null || item.name() == null || !Boolean.TRUE.equals(item.edgeUnstated())) continue;
            String name = item.name().strip();
            OutputCaseDto c = hidden.stream().filter(x -> x.name().equals(name) && OutputRunService.required(name)).findFirst().orElse(null);
            if (c == null || item.facts() == null || item.facts().isEmpty()) continue;
            if (hasEdgeToken(c.input(), limits, zeroMatters.apply(c))) {
                out.putIfAbsent(name, "입력이 한도와 같은 값이나 0 값을 쓰는데, 고른 근거 사실 어디에도 그 값이 포함되는지 빠지는지 말하는 기록이 없습니다. "
                        + "이 사례는 한도보다 확실히 낮거나 높은 값, 0이 아닌 금액으로 다시 쓰세요(한도와 같은 값, 0 값은 optional_ 사례에서만 씁니다)");
            }
        }
        return out;
    }

    /** 근거 사실을 하나도 못 골랐다고 한(edgeUnstated 이고 facts 가 빈) 필수 사례 이름 */
    static List<String> emptyBasisNames(BasisPickDto got, List<OutputCaseDto> hidden) {
        List<String> out = new ArrayList<>();
        if (got == null || got.cases() == null) return out;
        for (var item : got.cases()) {
            if (item == null || item.name() == null || !Boolean.TRUE.equals(item.edgeUnstated())) continue;
            String name = item.name().strip();
            boolean empty = item.facts() == null || item.facts().isEmpty();
            if (empty && !out.contains(name) && hidden.stream().anyMatch(x -> x.name().equals(name) && OutputRunService.required(name))) out.add(name);
        }
        return out;
    }

    /** 한도 값이 든 사실 번호 안내(BASIS 다시 묻기 힌트). 없으면 빈 문자열 */
    static String limitFactHint(List<BlueprintDto.Fact> pool, Set<String> limits) {
        if (limits == null || limits.isEmpty()) return "";
        List<Integer> nums = new ArrayList<>();
        for (int i = 0; i < pool.size(); i++) {
            String text = pool.get(i).text().replaceAll("(?<=\\d),(?=\\d{3})", "");
            Matcher m = INPUT_NUMBER.matcher(text);
            while (m.find()) if (limits.contains(m.group(1).replaceFirst("^0+(?=\\d)", ""))) { nums.add(i + 1); break; }
        }
        return nums.isEmpty() ? "" : "한도 값이 들어 있는 사실 번호: " + nums.stream().limit(6).map(String::valueOf).collect(java.util.stream.Collectors.joining(", "));
    }

    /** 필수 사례를 optional 로 내린다(이름만 바꿈: 빈 optional 번호로) */
    static List<OutputCaseDto> demoted(List<OutputCaseDto> list, Collection<String> names) {
        int next = 1;
        for (var c : list) if (c.name().startsWith(OutputCaseDto.OPTIONAL)) next = Math.max(next, 1 + parseIndex(c.name()));
        List<OutputCaseDto> out = new ArrayList<>();
        for (var c : list) {
            if (names.contains(c.name()) && OutputRunService.required(c.name())) {
                out.add(new OutputCaseDto(OutputCaseDto.OPTIONAL + next++, c.target(), c.targetsFlaw(), c.basis(), c.input(), c.expected(), c.plan()));
            } else out.add(c);
        }
        return out;
    }

    private static int parseIndex(String name) {
        Matcher m = Pattern.compile("(\\d+)$").matcher(name);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static final Pattern INPUT_NUMBER = Pattern.compile("(?<![\\d.])(\\d+)(?![\\d.])");
    private static final Pattern INPUT_TIME = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d)");

    /** 입력에 한도(limits: 숫자, "17:20" 꼴 시각)와 같은 값이나 0 값 토큰이 실제로 있는가 */
    static boolean hasEdgeToken(String input, Set<String> limits) {
        return hasEdgeToken(input, limits, v -> false);
    }

    /** sameOutput: 0 토큰 하나를 다른 값으로 바꾼 입력이 원래와 같은 출력을 내는가(그러면 그 0 은 결과를 바꾸지 않으니 세지 않는다) */
    static boolean hasEdgeToken(String input, Set<String> limits, Predicate<String> sameOutput) {
        if (input == null) return false;
        Matcher t = INPUT_TIME.matcher(input);
        while (t.find()) if (limits != null && limits.contains(Integer.parseInt(t.group(1)) + ":" + t.group(2))) return true;
        StringBuilder masked = new StringBuilder(input); // 날짜는 같은 길이의 빈칸으로 가려 자리가 어긋나지 않게 한다
        Matcher d = Pattern.compile("\\d{4}-\\d{2}-\\d{2}").matcher(input);
        while (d.find()) for (int i = d.start(); i < d.end(); i++) masked.setCharAt(i, ' ');
        Matcher n = INPUT_NUMBER.matcher(masked);
        while (n.find()) {
            String digits = n.group(1).replaceFirst("^0+(?=\\d)", "");
            if (limits != null && limits.contains(digits)) return true;
            if ("0".equals(digits) && !sameOutput.test(input.substring(0, n.start(1)) + "7" + input.substring(n.end(1)))) return true;
        }
        return false;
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
