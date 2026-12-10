package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 사례 입력의 ID 인자를 코드가 R-2031 같은 번호 꼴로 채운다(좋은_과제_기준.md Q8).
 * 모델이 ID 자리에 낱말(우선하나, 하루전)이나 가나다 이름을 쓰던 것을, 이름이 id·번호·코드로 끝나는 문자열 인자를 찾아 같은 값은 같은 번호로 바꾼다.
 * 이미 번호 꼴인 값은 그대로 둔다. 모델을 부르지 않는다
 */
final class OutputIdService {

    private static final Pattern REAL = Pattern.compile("[A-Z]{1,4}-\\d{3,5}");
    /** 매개변수 이름이 ID 인가: id, applicantId, orderNo, receiptNumber, memberCode, 접수번호 */
    private static final Pattern ID_PARAM = Pattern.compile("^(?:id|ID)$|.*(?:[a-z0-9]Id|ID|Number|No|Code|번호)$");
    private static final List<String> PREFIXES = List.of("R", "M", "ORD", "TK", "AP", "C", "N");

    private OutputIdService() {}

    /** 명령 이름 → ID 인 인자 위치들(0부터). 없으면 빈 맵 */
    static Map<String, Set<Integer>> idArgs(CommandListDto list, List<String> api) {
        Map<String, List<String>> names = new HashMap<>();
        for (String a : nz(api)) {
            var s = OutputCaseService.signature(a);
            if (s != null) names.put(s.method(), OutputCaseService.paramNames(a));
        }
        Map<String, Set<Integer>> out = new LinkedHashMap<>();
        for (Command c : nz(list.commands())) {
            List<String> params = names.getOrDefault(c.method(), List.of());
            Set<Integer> idx = new HashSet<>();
            for (int i = 0; i < c.args().size() && i < params.size(); i++) {
                if (c.args().get(i) == ArgType.STRING && ID_PARAM.matcher(params.get(i)).matches()) idx.add(i);
            }
            if (!idx.isEmpty()) out.put(c.name(), idx);
        }
        return out;
    }

    /**
     * 매개변수 이름이 ID 같지 않아도(department, memoKey) 값이 가나다 차례 이름(부서가, 부서나, 메모다)이면 그 인자도 ID 로 본다.
     * 사례 입력의 문자열 인자 위치 가운데 값이 차례 이름으로 걸린 위치를 더한다. 값이 한 글자 한글인 경우도 같다
     */
    private static Map<String, Set<Integer>> withSequenced(Map<String, Set<Integer>> idArgs, CommandListDto list, List<OutputCaseDto> cases) {
        Set<String> suspect = new HashSet<>();
        for (OutputCaseDto c : cases) if (c.input() != null) suspect.addAll(OutputQualityService.badIdsInInput(c.input()));
        if (suspect.isEmpty()) return idArgs;
        Map<String, Set<Integer>> out = new LinkedHashMap<>();
        idArgs.forEach((k, v) -> out.put(k, new HashSet<>(v)));
        Map<String, Command> byName = new HashMap<>();
        for (Command c : nz(list.commands())) byName.put(c.name(), c);
        for (OutputCaseDto c : cases) {
            if (c.input() == null) continue;
            for (String raw : c.input().split("\n")) {
                List<String> t = OutputCaseService.tokens(raw.strip());
                Command cmd = t == null || t.isEmpty() ? null : byName.get(t.getFirst());
                if (cmd == null) continue;
                for (int i = 0; i < cmd.args().size() && i + 1 < t.size(); i++) {
                    if (cmd.args().get(i) == ArgType.STRING && suspect.contains(t.get(i + 1))) out.computeIfAbsent(cmd.name(), k -> new HashSet<>()).add(i);
                }
            }
        }
        return out;
    }

    /** 이 명령 목록의 ID 접두어(클래스 이름에서 정한다: 사례 단계 전에도 알 수 있어 작성 단계가 업무 자료의 ID 를 같은 꼴로 쓰게 한다) */
    static String prefixOf(CommandListDto list) {
        return PREFIXES.get(Math.floorMod(String.valueOf(list.className()).hashCode(), PREFIXES.size()));
    }

    /**
     * 작성 입력에 붙는 줄: 명령이 ID 값을 받으면 업무 자료가 그 대상을 같은 꼴(접두어-4자리 숫자)의 ID 로 적게 한다(이름만 쓰면 응시자가 기록과 명령의 대상을 잇지 못한다, 6차 검토).
     * ID 값을 받는 명령이 없으면 빈 문자열
     */
    static String writingLine(CommandListDto list, List<String> api) {
        if (idArgs(list, api).isEmpty()) return "";
        String prefix = prefixOf(list);
        return "\nIDs: some commands take an id value, and code gives every such id the shape " + prefix + "-NNNN (NNNN = four digits, e.g. " + prefix + "-1042). "
                + "When an artifact refers to one of those records (an order, a receipt, a member, a request), write its id in that same shape (" + prefix + "-NNNN, other digits are fine), "
                + "never by a name or a word alone, so the candidate can match the artifacts to the case inputs. "
                + "Put the id inside a sentence or row the artifact already has about that record (\"AP-1042 접수 건은 4월 27일 17시 20분에 들어와 …\"); "
                + "never start a speaker's remark with the id and then repeat the speaker's name in the same line, never add a separate sentence whose only content is an id "
                + "(no \"아래에 보관한 화면의 접수 번호는 …이다\"), and in a data table every row names its record the same way (an id column, or the id and name in the same layout in every row, never an id in some rows and a bare name in others).\n";
    }

    /** ID 인자의 값을 번호 꼴로 바꾼 사례들(모든 사례에서 같은 값은 같은 번호). ID 인자가 없으면 그대로 */
    static List<OutputCaseDto> filled(CommandListDto list, List<String> api, List<OutputCaseDto> cases) {
        Map<String, Set<Integer>> idArgs = withSequenced(idArgs(list, api), list, cases);
        if (idArgs.isEmpty()) return cases;
        String prefix = prefixOf(list);
        Map<String, String> mapping = new LinkedHashMap<>();
        Set<String> taken = new HashSet<>();
        for (OutputCaseDto c : cases) if (c.input() != null) collectReal(c.input(), idArgs, taken);
        List<OutputCaseDto> out = new ArrayList<>();
        for (OutputCaseDto c : cases) {
            if (c.input() == null) {
                out.add(c);
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (String raw : c.input().replace("\r\n", "\n").split("\n", -1)) {
                sb.append(rewritten(raw, idArgs, prefix, mapping, taken)).append('\n');
            }
            String text = sb.toString().replaceFirst("\\n$", "");
            out.add(text.equals(c.input()) ? c : new OutputCaseDto(c.name(), c.target(), c.targetsFlaw(), c.basis(), text, c.expected(), c.plan()));
        }
        return out;
    }

    private static void collectReal(String input, Map<String, Set<Integer>> idArgs, Set<String> taken) {
        for (String raw : input.split("\n")) {
            List<String> t = OutputCaseService.tokens(raw.strip());
            if (t == null || t.isEmpty() || !idArgs.containsKey(t.getFirst())) continue;
            for (int i : idArgs.get(t.getFirst())) if (i + 1 < t.size() && REAL.matcher(t.get(i + 1)).matches()) taken.add(t.get(i + 1));
        }
    }

    private static String rewritten(String raw, Map<String, Set<Integer>> idArgs, String prefix, Map<String, String> mapping, Set<String> taken) {
        String s = raw.strip();
        if (s.isEmpty() || s.startsWith("#")) return raw;
        List<String> t = OutputCaseService.tokens(s);
        if (t == null || t.isEmpty() || !idArgs.containsKey(t.getFirst())) return raw;
        boolean changed = false;
        for (int i : idArgs.get(t.getFirst())) {
            if (i + 1 >= t.size()) continue;
            String v = t.get(i + 1);
            if (REAL.matcher(v).matches() && v.startsWith(prefix + "-")) continue;
            t.set(i + 1, mapping.computeIfAbsent(v, k -> REAL.matcher(k).matches() ? samePrefix(k, prefix, taken) : next(k, prefix, taken)));
            changed = true;
        }
        if (!changed) return raw;
        StringBuilder sb = new StringBuilder();
        for (String token : t) {
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(token.isEmpty() || token.contains(" ") || token.contains("\t") ? "\"" + token + "\"" : token);
        }
        return sb.toString();
    }

    /**
     * 14차 검토 shared, print, complaint: 사례 모델이 쓴 번호 꼴 ID 의 접두어(D-1042, CIV-2185)가 작성 단계가 받은 접두어(AP, ORD)와 달라 업무 자료의 ID 와 이어지지 않았다.
     * 숫자는 살리고 접두어만 바꾼다(D-1042 는 AP-1042). 이미 그 번호를 쓰면 다음 번호로
     */
    private static String samePrefix(String value, String prefix, Set<String> taken) {
        String id = prefix + value.substring(value.indexOf('-'));
        return taken.add(id) ? id : next(value, prefix, taken);
    }

    /** 값에서 정한 4자리 번호(1000~9999). 이미 쓴 번호면 다음 번호로 */
    private static String next(String value, String prefix, Set<String> taken) {
        int n = 1000 + Math.floorMod(value.hashCode() * 31 + 7, 9000);
        String id = prefix + "-" + n;
        while (!taken.add(id)) {
            n = n >= 9999 ? 1000 : n + 1;
            id = prefix + "-" + n;
        }
        return id;
    }
}
