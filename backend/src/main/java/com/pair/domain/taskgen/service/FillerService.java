package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.FillerDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 단계 4' 관련 적은 자료(E6·M6)의 입력 만들기와 결과 다듬기. 모델은 StageCallService 로 부른다(호출은 파이프라인이 한다).
 * 입력은 시나리오, 관련 적은 자료 목록(파일 이름, 한 줄 내용), 필요한 묶음의 파일 이름뿐이다. 결함·사실·사례·정답은 주지 않는다(결함을 모르는 단계).
 */
final class FillerService {

    private FillerService() {}

    /** 단계 입력(파일 하나 약 3000자 기준) */
    static String input(BlueprintDto bp) {
        StringBuilder sb = new StringBuilder("[상황]\n").append(bp.scenario()).append("\n\n[만들 파일]\n");
        for (var f : bp.fillers()) sb.append("- ").append(f.path()).append(": ").append(f.summary()).append('\n');
        sb.append("\n[함께 있는 다른 파일의 이름(내용은 모름, 이 파일들을 부르거나 인용하지 않는다)]\n");
        for (String n : bp.neededFiles()) sb.append("- ").append(n).append('\n');
        sb.append("\n[파일 하나의 분량] 한글·코드 합쳐 약 3000자(이보다 짧으면 안 된다)\n");
        return sb.toString();
    }

    /** 파일마다 따로 부를 입력들(동시 호출용). 같은 시나리오·필요한 묶음 이름에 파일 하나씩만 만들게 한다. 헷갈리는 자료는 표시한다 */
    static List<String> inputs(BlueprintDto bp, int perFileChars, String feedback) {
        Map<String, Integer> chars = new LinkedHashMap<>();
        bp.fillers().forEach(f -> chars.put(f.path(), perFileChars));
        return inputs(bp, chars, feedback);
    }


    /**
     * 문서 종류별 분량 상한(DocKindService.limitOf)을 넘는 파일의 글자 수를 상한으로 줄이고, 줄인 만큼을 상한에 여유가 있는 파일에 나눈다
     * (자료 전체가 맥락 한도의 2배를 못 채우지 않게). 여유가 모자라면 그대로 둔다: 자료 전체 검사가 알린다
     */
    static Map<String, Integer> capByKind(BlueprintDto bp, Map<String, Integer> chars) {
        Map<String, Integer> out = new LinkedHashMap<>(chars);
        Map<String, Integer> cap = new LinkedHashMap<>();
        for (String path : chars.keySet()) {
            DocKindService.Limit l = path.endsWith(".pdf") ? DocKindService.limitOf(kindOf(bp, path)) : null;
            cap.put(path, l == null ? Integer.MAX_VALUE : (int) (l.chars() * FILLER_CAP_MARGIN));
        }
        int excess = 0;
        for (var e : out.entrySet()) {
            int over = e.getValue() - cap.get(e.getKey());
            if (over > 0) { excess += over; e.setValue(cap.get(e.getKey())); }
        }
        for (int round = 0; excess > 0 && round < 5; round++) {
            List<String> room = out.entrySet().stream().filter(e -> cap.get(e.getKey()) - e.getValue() >= 100).map(Map.Entry::getKey).toList();
            if (room.isEmpty()) break;
            int share = (int) Math.ceil(excess / (double) room.size() / 100.0) * 100;
            for (String p : room) {
                int add = Math.min(share, Math.min(excess, cap.get(p) - out.get(p)));
                out.put(p, out.get(p) + add);
                excess -= add;
            }
        }
        return out;
    }

    /** 파일 분량을 상한의 이 비율까지만 잡는다(모델이 목표보다 길게 쓰는 만큼의 여유) */
    private static final double FILLER_CAP_MARGIN = 0.9;
    /** 파일마다 분량이 다른 입력들(BIZ: MaterialGateService.bizFillerChars) */
    static List<String> inputs(BlueprintDto bp, Map<String, Integer> requested, String feedback) {
        Map<String, Integer> charsByPath = capByKind(bp, requested);
        List<String> out = new ArrayList<>();
        for (var f : bp.fillers()) {
            StringBuilder sb = new StringBuilder("[상황]\n").append(bp.scenario()).append("\n\n[만들 파일: 이 파일 하나만 만든다]\n");
            sb.append("- ").append(f.path()).append(": ").append(f.summary()).append('\n');
            if (f.confusingFlag()) {
                sb.append("\n[헷갈리는 자료] 이 파일은 과제와 같은 영역의 이름·내용으로 실제처럼 그럴듯하게 쓴다(예: 옛 정책, 지난 버전, 비슷한 기능의 다른 클래스). ")
                        .append("다만 어떤 규칙이 맞는지 결론짓지 않고, 필요한 파일의 로직을 대신 설명하거나 정답·판단 근거로 읽힐 문장·값은 쓰지 않는다.\n");
            }
            if (f.path().endsWith(".pdf")) sb.append('\n').append(DocKindService.promptFor(kindOf(bp, f.path()), DocKindService.cast(bp), f.path()));
            sb.append("\n[함께 있는 다른 파일의 이름(내용은 모름, 이 파일들을 부르거나 인용하지 않는다)]\n");
            for (String n : bp.neededFiles()) sb.append("- ").append(n).append('\n');
            for (var o : bp.fillers()) if (!o.path().equals(f.path())) sb.append("- ").append(o.path()).append('\n');
            sb.append("\n[파일 하나의 분량] 한글·코드 합쳐 약 ").append(charsByPath.getOrDefault(f.path(), 800)).append("자(이보다 짧으면 안 된다)\n");
            if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
            out.add(sb.toString());
        }
        return out;
    }

    /** 파일별 결과를 하나로 합친다 */
    static FillerDto merge(List<FillerDto> parts) {
        List<DevDraftDto.FileDraft> all = new ArrayList<>();
        for (FillerDto p : parts) if (p != null && p.files() != null) all.addAll(p.files());
        return new FillerDto(all);
    }

    /** 설계도가 정한 경로의 파일만, 비지 않은 것만, 같은 경로는 처음 것만 남긴다 */
    static FillerDto sanitized(FillerDto raw, BlueprintDto bp) {
        Set<String> want = new LinkedHashSet<>();
        bp.fillers().forEach(f -> want.add(f.path()));
        Map<String, DevDraftDto.FileDraft> out = new LinkedHashMap<>();
        if (raw != null && raw.files() != null) {
            for (var f : raw.files()) {
                if (f == null || f.path() == null || f.content() == null || f.content().isBlank()) continue;
                String p = f.path().strip();
                if (want.contains(p)) out.putIfAbsent(p, new DevDraftDto.FileDraft(p, f.content()));
            }
        }
        return new FillerDto(new ArrayList<>(out.values()));
    }

    /** DEV: 관련 적은 자료 파일(경로 → 글) */
    static List<DevDraftDto.FileDraft> devFiles(FillerDto f) {
        return f == null ? List.of() : nz(f.files());
    }

    /**
     * 필요한 문서와 관련 적은 문서에 종류를 함께 정한다(같은 계획 안에서 종류가 한쪽으로 쏠리지 않고, 겉모양으로 필요한 문서와 가려지지 않게).
     * 필요한 문서 목록 뒤에 관련 적은 문서를 붙여 정하고 관련 적은 문서의 것만 돌려준다
     */
    static String kindOf(BlueprintDto bp, String path) {
        List<BlueprintDto.Doc> all = new ArrayList<>(nz(bp.docs()));
        for (var f : nz(bp.fillers())) if (f.path().endsWith(".pdf")) all.add(new BlueprintDto.Doc(f.path(), f.summary()));
        return DocKindService.assign(all).get(path);
    }

    /** BIZ: .pdf 는 문서 종류 틀(머리 정보·소제목·표)로 찍는다. "## " 소제목마다 섹션으로 나눈다(PDF 에는 이어 찍힌다). 머리 정보는 코드가 채우고 바로잡는다 */
    static List<BizDraftDto.DocDraft> bizDocs(FillerDto f, BlueprintDto bp) {
        List<BizDraftDto.DocDraft> docs = new ArrayList<>();
        for (var x : devFiles(f)) {
            if (!x.path().endsWith(".pdf")) continue;
            docs.add(new BizDraftDto.DocDraft(x.path(), DocKindService.withHead(kindOf(bp, x.path()), x.path(), sections(x.content()), DocKindService.cast(bp))));
        }
        return docs;
    }

    /** 글을 "## " 소제목 앞에서 섹션으로 나눈다(소제목이 없으면 한 섹션). 마크다운 틀 밖의 기호(`)는 뺀다 */
    static List<String> sections(String text) {
        String clean = text.replace("\r", "").replace("`", "").strip();
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSection = false; // 머리 정보는 첫 소제목 섹션에 붙인다
        for (String line : clean.split("\n", -1)) {
            if (line.startsWith("## ")) {
                if (inSection) {
                    out.add(cur.toString().strip());
                    cur.setLength(0);
                }
                inSection = true;
            }
            cur.append(line).append('\n');
        }
        if (!cur.toString().isBlank()) out.add(cur.toString().strip());
        return out;
    }

    /**
     * BIZ: 관련 적은 문서·CSV 를 뺀 과제(필요한 자료만). 관련 적은 자료는 따로 점검(FILLER 관문)하므로 답 노출·정답 키·일관성·풀이 점검은 이것만 읽는다.
     * 자료 글자의 약 3/4 이 관련 적은 자료라 점검 입력이 크게 준다
     */
    static BizDraftDto withoutFillers(BizDraftDto d, BlueprintDto bp) {
        if (d == null || bp == null || bp.fillers() == null || bp.fillers().isEmpty()) return d;
        Set<String> skip = new LinkedHashSet<>();
        bp.fillers().forEach(f -> skip.add(f.path()));
        List<BizDraftDto.DocDraft> docs = d.documents() == null ? null : d.documents().stream().filter(x -> !skip.contains(x.path())).toList();
        List<DevDraftDto.FileDraft> csvs = d.csvFiles() == null ? null : d.csvFiles().stream().filter(x -> !skip.contains(x.path())).toList();
        return new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.followUps(), docs, csvs, d.checklist(), d.trap(),
                d.questions(), d.difficulty(), d.competencies(), d.trapKeywords(), d.judgmentPoints(), d.hiddenFlaws());
    }

    /** BIZ: .csv 는 그대로 */
    static List<DevDraftDto.FileDraft> bizCsvs(FillerDto f) {
        return devFiles(f).stream().filter(x -> x.path().endsWith(".csv")).toList();
    }
}
