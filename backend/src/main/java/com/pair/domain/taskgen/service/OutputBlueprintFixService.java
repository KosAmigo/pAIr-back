package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.blank;
import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 출력 비교형 DEV 설계도의 기계적 수정(BlueprintPatchService 틀의 개발 쪽 규칙). 모델을 다시 부르지 않고 코드가 고칠 수 있는 위반만 고친다.
 * 뜻을 바꾸는 수정(결함 겨냥 여부, 사례 내용, 결함 문장)은 하지 않는다: 그런 위반은 남겨 두어 패치 호출이 고친다.
 * <ul>
 *   <li>사례 이름: 종류(sample/required/optional, 앞 낱말로 판단)별로 계획 순서대로 sample_1, required_1, optional_1… 로 다시 붙인다.
 *       결함의 caughtBy·separatedBy 도 새 이름으로 바꾼다. 모델이 지은 이름은 숨김 _gen/cases.json 의 plan 칸에만 남긴다(이름에서 규칙이 새지 않게)</li>
 *   <li>optional 사례가 개수보다 많으면 결함이 가리키지 않는 뒤쪽 것을 뺀다</li>
 *   <li>함정 핵심어: 빈 값·겹침을 빼고 5개를 넘으면 앞 5개만</li>
 *   <li>명령 이름: 대문자가 아니면 대문자로(사례 situation 의 같은 낱말도 함께)</li>
 *   <li>commandList.javaImport: 패키지는 맞는데 클래스 이름이 className 과 다르면 className 으로</li>
 * </ul>
 */
final class OutputBlueprintFixService {

    private OutputBlueprintFixService() {}

    private static final Pattern LOWER_COMMAND = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    private static final Pattern PACKAGE_CLASS = Pattern.compile("([a-z][a-z0-9]*)\\.[A-Za-z]\\w*");
    private static final Pattern NUMBERED = Pattern.compile("(sample|required|optional)_\\d+");

    /** 고친 설계도와 이름 바꿈(새 이름 → 모델이 지은 이름. 처음부터 번호 이름이면 이전에 기억한 이름) */
    record Fixed(DevOutputBlueprintDto blueprint, Map<String, String> planNames) {}

    /**
     * raw 를 고친다. minutes: 제한시간(사례 개수 기준), known: 이전 수정에서 기억한 이름(번호 이름 → 모델이 지은 이름).
     * notes 에 고친 내용을 한 줄씩 더한다(report blueprintFixes)
     */
    static Fixed fix(DevOutputBlueprintDto raw, int minutes, Map<String, String> known, List<String> notes) {
        if (raw == null) return new Fixed(null, known);
        List<CasePlan> plans = new ArrayList<>(raw.plans());
        CommandListDto commands = upperCommands(raw.commandList(), plans, notes);
        plans = trimOptional(plans, nz(raw.flaws()), OutputCaseService.counts(minutes)[2], notes);
        Map<String, String> rename = new LinkedHashMap<>();
        Map<String, String> planNames = new LinkedHashMap<>();
        Map<String, Integer> next = new LinkedHashMap<>();
        List<CasePlan> renamed = new ArrayList<>();
        int changed = 0;
        for (CasePlan c : plans) {
            String old = c.name() == null ? "" : c.name().strip();
            String kind = kindOf(old);
            if (kind == null) {
                renamed.add(c);
                continue;
            }
            String now = kind + "_" + next.merge(kind, 1, Integer::sum);
            if (!now.equals(old)) changed++;
            rename.putIfAbsent(key(old), now);
            planNames.put(now, NUMBERED.matcher(old).matches() ? known.getOrDefault(old, old) : old);
            renamed.add(new CasePlan(now, c.situation(), c.expected(), c.basis(), c.targetsFlaw()));
        }
        if (changed > 0) notes.add("사례 이름 " + changed + "개를 번호 이름(sample_N, required_N, optional_N)으로 바꿈");
        List<BlueprintDto.Flaw> flaws = nz(raw.flaws()).stream().map(f -> f == null ? null
                : new BlueprintDto.Flaw(f.what(), f.where(), f.evidence(), mapped(f.caughtBy(), rename), f.wrongAnswer(), mapped(f.separatedBy(), rename))).toList();
        return new Fixed(new DevOutputBlueprintDto(raw.title(), raw.summary(), raw.code(), raw.category(), raw.competencies(), raw.scenario(), raw.api(),
                raw.facts(), flaws, raw.judgments(), keywords(raw.trapKeywords(), notes), javaImport(commands, notes), renamed, raw.neededFiles(), raw.fillers(), raw.artifacts()),
                planNames);
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper READER = new com.fasterxml.jackson.databind.ObjectMapper()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * 설계도에 차례 이름 ID(주문가, 주문나)가 있으면 R-1001 꼴 번호 ID 로 바꾼다(모델에게 PATCH 를 물어 고치게 하던 것).
     * 설계도 글 전체에서 한글 낱말 단위(앞뒤가 한글이 아닐 때)로만 바꾸고, 바꾼 뒤에도 차례 이름이 더 줄지 않거나 읽히지 않으면 원본을 그대로 돌려준다
     */
    static DevOutputBlueprintDto renamedSequencedIds(DevOutputBlueprintDto raw, List<String> notes) {
        if (raw == null) return null;
        String json = StageCallService.json(raw);
        List<String> bad = OutputQualityService.badIdsInText(json).stream().filter(w -> w.length() >= 3 && w.chars().allMatch(c -> c >= '가' && c <= '힣')).toList();
        if (bad.isEmpty()) return raw;
        Map<String, String> names = new LinkedHashMap<>();
        int n = 1000;
        for (String w : bad) names.put(w, "R-" + (++n));
        String out = json;
        for (var e : names.entrySet().stream().sorted((a, b) -> b.getKey().length() - a.getKey().length()).toList()) {
            out = out.replaceAll("(?<![가-힣\\d])" + Pattern.quote(e.getKey()) + "(?![가-힣])", e.getValue()); // 숫자 바로 뒤의 낱말(10명, 0원 꼴)은 ID 자리가 아니라 건드리지 않는다
        }
        try {
            DevOutputBlueprintDto fixed = READER.readValue(out, DevOutputBlueprintDto.class);
            if (OutputQualityService.badIdsInText(StageCallService.json(fixed)).size() >= OutputQualityService.badIdsInText(json).size()) return raw;
            notes.add("차례 이름 ID " + names.size() + "개를 번호 꼴 ID(R-1001…)로 바꿈");
            return fixed;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return raw;
        }
    }

    /** 제한시간의 optional 개수(want)보다 많으면 결함이 가리키지 않는 뒤쪽 optional 을 뺀다(이름을 바꾸기 전에) */
    private static List<CasePlan> trimOptional(List<CasePlan> plans, List<BlueprintDto.Flaw> flaws, int want, List<String> notes) {
        long optional = plans.stream().filter(c -> c != null && "optional".equals(kindOf(nameOf(c)))).count();
        if (optional <= want) return plans;
        Set<String> referenced = new HashSet<>();
        for (var f : flaws) {
            if (f == null) continue;
            if (f.caughtBy() != null) referenced.add(key(f.caughtBy()));
            if (f.separatedBy() != null) referenced.add(key(f.separatedBy()));
        }
        List<CasePlan> out = new ArrayList<>(plans);
        long extra = optional - want;
        for (int i = out.size() - 1; i >= 0 && extra > 0; i--) {
            CasePlan c = out.get(i);
            if (c != null && "optional".equals(kindOf(nameOf(c))) && !referenced.contains(key(nameOf(c)))) {
                notes.add("optional 사례가 많아 결함이 가리키지 않는 " + nameOf(c) + " 를 뺌");
                out.remove(i);
                extra--;
            }
        }
        return out;
    }

    private static String nameOf(CasePlan c) {
        return c.name() == null ? "" : c.name().strip();
    }

    private static String key(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    /** 앞 낱말로 본 사례 종류(sample/required/optional). 모르면 null(이름 검사가 위반으로 남긴다) */
    private static String kindOf(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String k : List.of("sample", "required", "optional")) {
            if (n.equals(k) || n.startsWith(k + "_") || n.startsWith(k + "-") || n.matches(k + "\\d+.*")) return k;
        }
        return null;
    }

    private static String mapped(String ref, Map<String, String> rename) {
        if (ref == null) return null;
        String v = rename.get(key(ref));
        return v == null ? ref : v;
    }

    private static List<String> keywords(List<String> raw, List<String> notes) {
        Set<String> seen = new LinkedHashSet<>();
        for (String k : nz(raw)) if (!blank(k)) seen.add(k.strip());
        List<String> out = new ArrayList<>(seen);
        if (out.size() > 5) {
            notes.add("함정 핵심어 " + out.size() + "개 중 앞 5개만 남김");
            out = out.subList(0, 5);
        }
        return out;
    }

    /** 대문자가 아닌 명령 이름을 대문자로 바꾸고, 사례 situation 에서 같은 낱말도 바꾼다(plans 를 그 자리에서 고친다) */
    private static CommandListDto upperCommands(CommandListDto l, List<CasePlan> plans, List<String> notes) {
        if (l == null || l.commands() == null) return l;
        List<CommandListDto.Command> out = new ArrayList<>();
        for (var c : l.commands()) {
            if (c == null || c.name() == null) {
                out.add(c);
                continue;
            }
            String name = c.name().strip();
            String upper = name.toUpperCase(Locale.ROOT);
            if (!name.equals(upper) && LOWER_COMMAND.matcher(name).matches()) {
                Pattern word = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(name) + "(?![A-Za-z0-9_])");
                plans.replaceAll(p -> p == null || p.situation() == null ? p
                        : new CasePlan(p.name(), word.matcher(p.situation()).replaceAll(Matcher.quoteReplacement(upper)), p.expected(), p.basis(), p.targetsFlaw()));
                notes.add("명령 이름 " + name + " 을 " + upper + " 로 바꿈");
                out.add(new CommandListDto.Command(upper, c.kind(), c.args(), c.method(), c.output(), c.order()));
            } else out.add(c);
        }
        return new CommandListDto(l.className(), l.javaImport(), l.pythonModule(), l.cppHeader(), l.cppDateHeader(), l.cppDateType(), l.cppDateTimeType(),
                l.constructorArgs(), out);
    }

    private static CommandListDto javaImport(CommandListDto l, List<String> notes) {
        if (l == null || blank(l.className()) || l.javaImport() == null) return l;
        Matcher m = PACKAGE_CLASS.matcher(l.javaImport().strip());
        if (!m.matches()) return l;
        String want = m.group(1) + "." + l.className().strip();
        if (want.equals(l.javaImport().strip())) return l;
        notes.add("javaImport " + l.javaImport() + " 를 " + want + " 로 바꿈(className 과 맞춤)");
        return new CommandListDto(l.className(), want, l.pythonModule(), l.cppHeader(), l.cppDateHeader(), l.cppDateType(), l.cppDateTimeType(),
                l.constructorArgs(), l.commands());
    }
}
