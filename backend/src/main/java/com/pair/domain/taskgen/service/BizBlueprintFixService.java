package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.blank;
import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * BIZ 설계도의 기계적 수정(BlueprintPatchService 틀의 비개발 쪽 규칙, StagedRunService.blueprintWithRetries 의 fix).
 * 모델을 다시 부르지 않고 답이 하나인 위반만 고친다. 결함·판단 지점·근거 문장·문항·숫자표처럼 뜻이 있는 칸은 건드리지 않는다(남은 위반은 패치 호출이 고친다).
 * 같은 설계도를 다시 넣어도 결과가 같다(멱등).
 * <ul>
 *   <li>경로·필요한 묶음 이름의 앞뒤 공백, 같은 경로의 관련 적은 자료 중복, 문서·표와 같은 경로의 관련 적은 자료를 뺀다</li>
 *   <li>함정 핵심어: 빈 값·겹침을 빼고 5개를 넘으면 앞 5개만</li>
 *   <li>문서 role: 파일 이름에 종류 말이 있으면 그 종류(프롬프트 규칙 "이름에 종류 말이 있으면 role 도 같은 종류")</li>
 *   <li>배경 사실(근거·판단·사례로 쓰이지 않는 문서 사실)이 시간별 상한·숫자 없는 것 5개를 넘으면 숫자도 항목 이름도 없는 것부터 뒤에서 뺀다.
 *       문서마다 사실이 2개는 남게 한다(기준 문서 5장 "사실 문장은 자료가 되는 기록이다")</li>
 * </ul>
 */
final class BizBlueprintFixService {

    private BizBlueprintFixService() {}

    static final int MAX_TRAP_KEYWORDS = 5;
    /** 배경 사실을 뺄 때 문서마다 남기는 사실 수 */
    static final int MIN_FACTS_PER_DOC = 2;

    static BizBlueprintDto fix(BizBlueprintDto raw, int minutes, List<String> notes) {
        if (raw == null) return null;
        List<BlueprintDto.Doc> docs = nz(raw.docs()).stream().filter(java.util.Objects::nonNull).map(d -> roleFromName(d, notes)).toList();
        List<BlueprintDto.Table> tables = nz(raw.tables()).stream().filter(java.util.Objects::nonNull)
                .map(t -> t.path() == null || t.path().equals(t.path().strip()) ? t : new BlueprintDto.Table(t.path().strip(), t.columns(), t.rows())).toList();
        List<String> needed = nz(raw.neededFiles()).stream().filter(n -> !blank(n)).map(String::strip).distinct().toList();
        if (!needed.equals(nz(raw.neededFiles()))) notes.add("필요한 묶음 이름의 공백·겹침 정리");
        needed = withEvidenceDocs(raw, docs, needed, notes);
        List<BlueprintDto.Filler> fillers = fillers(raw.fillers(), docs, tables, notes);
        List<String> keywords = keywords(raw.trapKeywords(), notes);
        BizBlueprintDto out = new BizBlueprintDto(raw.title(), raw.summary(), raw.code(), raw.category(), raw.competencies(), raw.scenario(), raw.facts(), raw.flaws(),
                raw.judgments(), keywords, raw.conclusion(), tables, raw.figures(), docs, raw.questionPlan(), raw.cases(), needed, fillers);
        return withFacts(out, backgroundTrimmed(out, minutes, notes));
    }

    /**
     * 함정 근거 문장(결함 근거, 문항 사례 근거, 판단 근거·선택지 사실)이 든 문서는 필요한 묶음이다(M6). 모델이 개수를 맞추려고 근거 문서를 목록에서 빼면
     * 그 문서가 관련 적은 자료처럼 분량·밀도 검사에서 빠진다(2026-12-03 4차 검토: channel 회의록, regional 메일)
     */
    private static List<String> withEvidenceDocs(BizBlueprintDto raw, List<BlueprintDto.Doc> docs, List<String> needed, List<String> notes) {
        Set<String> evidence = new LinkedHashSet<>(BizBlueprintService.usedFactTexts(raw.toBlueprint()));
        evidence.remove(GenTextService.norm(""));
        Set<String> docPaths = new LinkedHashSet<>();
        docs.forEach(d -> docPaths.add(d.path()));
        List<String> out = new ArrayList<>(needed);
        for (var f : nz(raw.facts())) {
            if (f == null || f.place() == null || f.text() == null || !docPaths.contains(f.place().strip()) || out.contains(f.place().strip())) continue;
            if (evidence.contains(GenTextService.norm(f.text()))) {
                out.add(f.place().strip());
                notes.add("함정 근거 문장이 든 문서를 필요한 묶음에 넣음: " + f.place().strip());
            }
        }
        return out;
    }

    private static BlueprintDto.Doc roleFromName(BlueprintDto.Doc d, List<String> notes) {
        if (d.path() == null) return d;
        String path = d.path().strip();
        String byName = DocKindService.guess(path.substring(path.lastIndexOf('/') + 1));
        String role = byName != null ? byName : d.role();
        if (java.util.Objects.equals(role, d.role()) && path.equals(d.path())) return d;
        if (!java.util.Objects.equals(role, d.role())) notes.add("문서 role 을 파일 이름의 종류로: " + path + " → " + role);
        return new BlueprintDto.Doc(path, role);
    }

    private static List<BlueprintDto.Filler> fillers(List<BlueprintDto.Filler> raw, List<BlueprintDto.Doc> docs, List<BlueprintDto.Table> tables, List<String> notes) {
        Set<String> taken = new LinkedHashSet<>();
        docs.forEach(d -> taken.add(d.path()));
        tables.forEach(t -> taken.add(t.path()));
        Map<String, BlueprintDto.Filler> out = new LinkedHashMap<>();
        int dropped = 0;
        for (var f : nz(raw)) {
            if (f == null || blank(f.path())) continue;
            String p = f.path().strip();
            if (taken.contains(p) || out.containsKey(p)) { dropped++; continue; }
            out.put(p, p.equals(f.path()) ? f : new BlueprintDto.Filler(p, f.summary(), f.confusing()));
        }
        if (dropped > 0) notes.add("관련 적은 자료 중 겹치는 경로 " + dropped + "개 뺌");
        return new ArrayList<>(out.values());
    }

    private static List<String> keywords(List<String> raw, List<String> notes) {
        List<String> k = nz(raw).stream().filter(s -> !blank(s)).map(String::strip).distinct().toList();
        if (k.size() > MAX_TRAP_KEYWORDS) k = k.subList(0, MAX_TRAP_KEYWORDS);
        if (!k.equals(nz(raw))) notes.add("함정 핵심어 정리(" + nz(raw).size() + "개 → " + k.size() + "개)");
        return k;
    }

    /** 배경 사실이 상한을 넘으면 숫자·항목 이름이 없는 것부터 뒤에서 뺀 사실 목록 */
    static List<BlueprintDto.Fact> backgroundTrimmed(BizBlueprintDto raw, int minutes, List<String> notes) {
        BlueprintDto b = raw.toBlueprint();
        List<BlueprintDto.Fact> facts = new ArrayList<>(nz(raw.facts()));
        Set<String> used = BizBlueprintService.usedFactTexts(b);
        Set<String> items = BizBlueprintService.itemNames(b);
        int removed = 0;
        while (true) {
            List<BlueprintDto.Fact> background = facts.stream().filter(f -> isBackground(f, used)).toList();
            List<BlueprintDto.Fact> bare = background.stream().filter(f -> bare(f, items)).toList();
            List<BlueprintDto.Fact> pool = bare.size() > BizBlueprintService.MAX_BACKGROUND_WITHOUT_NUMBER ? bare
                    : background.size() > BizBlueprintService.maxBackgroundFacts(minutes) ? (bare.isEmpty() ? background : bare) : List.of();
            BlueprintDto.Fact drop = null;
            for (int i = pool.size() - 1; i >= 0 && drop == null; i--) {
                var f = pool.get(i);
                if (facts.stream().filter(x -> f.place().equals(x.place())).count() > MIN_FACTS_PER_DOC) drop = f;
            }
            if (drop == null) break;
            facts.remove(drop);
            removed++;
        }
        if (removed > 0) notes.add("배경 사실 " + removed + "개 뺌(시간별 상한·숫자 없는 배경 사실 5개)");
        return facts;
    }

    private static boolean isBackground(BlueprintDto.Fact f, Set<String> used) {
        return f != null && f.place() != null && !"description".equals(f.place()) && !used.contains(GenTextService.norm(f.text()));
    }

    private static boolean bare(BlueprintDto.Fact f, Set<String> items) {
        return BizNumbersService.numbers(f.text()).isEmpty() && items.stream().noneMatch(f.text()::contains);
    }

    private static BizBlueprintDto withFacts(BizBlueprintDto b, List<BlueprintDto.Fact> facts) {
        return new BizBlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), facts, b.flaws(), b.judgments(), b.trapKeywords(),
                b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
    }
}
