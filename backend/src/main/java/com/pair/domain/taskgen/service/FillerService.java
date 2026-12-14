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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 단계 4' 관련 적은 자료(E6·M6)의 입력 만들기와 결과 다듬기. 모델은 StageCallService 로 부른다(호출은 파이프라인이 한다).
 * 입력은 시나리오, 관련 적은 자료 목록(파일 이름, 한 줄 내용), 필요한 묶음의 파일 이름뿐이다. 결함·사실·사례·정답은 주지 않는다(결함을 모르는 단계).
 */
final class FillerService {

    private FillerService() {}

    /** DEV 필러 크기 균형 검사 이름(걸리면 관련 적은 자료 단계를 다시 돈다) */
    static final String SIZE_CHECK = "필러 크기 균형";

    /** 단계 입력(파일 하나 약 3000자 기준) */
    static String input(BlueprintDto bp) {
        StringBuilder sb = new StringBuilder("[상황]\n").append(bp.scenario()).append("\n\n[만들 파일]\n");
        for (var f : bp.fillers()) sb.append("- ").append(f.path()).append(": ").append(f.summary()).append('\n');
        sb.append("\n[함께 있는 다른 파일의 이름(내용은 모름, 이 파일들을 부르거나 인용하지 않는다)]\n");
        for (String n : bp.neededFiles()) sb.append("- ").append(n).append('\n');
        sb.append("\n[파일 하나의 분량] 한글·코드 합쳐 약 3000자(이보다 짧으면 안 된다)\n");
        return sb.toString();
    }

    /**
     * DEV 필러 파일마다 쓸 글자 수. 필러가 모두 필요한 파일보다 크면 크기만 보고 필요한 파일을 고를 수 있다(M6 정신).
     * 그래서 필러의 절반은 필요한 파일 크기 분포에서 뽑은 크기(필요한 파일의 1.1배)로 쓰고, 나머지가 남은 분량(합계는 그대로)을 나눠 쓴다.
     * 필러가 1개거나 평균(per)이 이미 필요한 파일 최대 이하면 모두 per 이다
     */
    static Map<String, Integer> devSizes(List<String> fillerPaths, List<Integer> neededSizes, int per) {
        Map<String, Integer> out = new LinkedHashMap<>();
        int n = fillerPaths.size();
        int maxNeeded = neededSizes.stream().mapToInt(Integer::intValue).max().orElse(0);
        if (n < 2 || maxNeeded <= 0 || per <= maxNeeded) {
            fillerPaths.forEach(p -> out.put(p, per));
            return out;
        }
        List<Integer> sorted = neededSizes.stream().sorted().toList();
        int smallCount = n / 2;
        int[] small = new int[n];
        int used = 0;
        int made = 0;
        for (int j = 0; j < n && made < smallCount; j += 2) {
            int idx = Math.min(sorted.size() - 1, (int) ((made + 0.5) * sorted.size() / smallCount));
            small[j] = Math.max(floorOf(maxNeeded), (int) Math.ceil(sorted.get(idx) * 1.1 / 100.0) * 100);
            used += small[j];
            made++;
        }
        int rest = n - smallCount;
        int each = Math.max(per, (int) Math.ceil((per * (double) n - used) / rest / 100.0) * 100);
        for (int j = 0; j < n; j++) out.put(fillerPaths.get(j), small[j] > 0 ? small[j] : each);
        return out;
    }

    /** 필러 바닥: 800자, 필요한 클래스가 작으면 그 최대의 0.9배(필요한 클래스보다 작은 필러를 쓸 수 있게) */
    static int floorOf(int maxNeeded) {
        return Math.max(1, Math.min(800, (int) (maxNeeded * 0.9)));
    }

    /** 크기 검사 허용 오차: 필러 최소가 필요한 클래스 최대의 이 배수 이하면 가려지지 않은 것으로 본다(55자 차이로 실패하지 않게) */
    static final double SIZE_TOLERANCE = 1.15;
    /** 크기 검사에 걸렸을 때 작은 필러만 다시 쓰는 최대 횟수. 그래도 걸리면 경고로 내려 저장한다 */
    static final int SIZE_REWRITES = 2;
    /** 한 번에 다시 쓰는 작은 필러 수 */
    static final int REWRITE_COUNT = 2;

    /**
     * 필요한 클래스 전부가 src 클래스 중 가장 작은 k개(k = 필요한 클래스 수)이고 필러 최소가 필요한 최대의 1.15배보다 크면 true(필러가 둘 이상일 때).
     * 순위 기준이라 필러가 하나라도 필요한 클래스 사이에 끼면 가려지지 않은 것이다
     */
    static boolean neededHiddenBySize(List<Integer> neededSizes, List<Integer> fillerSizes) {
        if (neededSizes.isEmpty() || fillerSizes.size() < 2) return false;
        return neededSizes.stream().mapToInt(Integer::intValue).max().getAsInt() * SIZE_TOLERANCE < fillerSizes.stream().mapToInt(Integer::intValue).min().getAsInt();
    }

    /** 작은 필러를 다시 쓸 때의 목표 글자 수 N(필요한 클래스 최대의 0.95배: 최대 1.2N이어도 허용 오차 안) */
    static int smallTarget(List<Integer> neededSizes) {
        int maxNeeded = neededSizes.stream().mapToInt(Integer::intValue).max().orElse(0);
        return Math.max(floorOf(maxNeeded), (int) Math.ceil(maxNeeded * 0.95 / 10.0) * 10);
    }

    /** 크기 균형 실패 설명: 작은 필러만 정확히 N자 안팎(최대 1.2N자)으로 다시 쓴다 */
    static String sizeProblem(List<Integer> neededSizes, List<Integer> fillerSizes) {
        int target = smallTarget(neededSizes);
        return "필요한 클래스 파일 최대 " + neededSizes.stream().mapToInt(Integer::intValue).max().orElse(0) + "자가 관련 적은 클래스 파일 최소 "
                + fillerSizes.stream().mapToInt(Integer::intValue).min().orElse(0) + "자보다 작아 크기 순위로 필요한 파일이 가려집니다. 가장 작은 필러 "
                + REWRITE_COUNT + "개만 정확히 " + target + "자 안팎(최대 " + (int) (target * 1.2) + "자, 필드 2개, 메서드 3개 이내)으로 다시 써야 합니다";
    }

    /** 이 크기 계획에서 작게 쓰기로 한 필러(가장 큰 값보다 작은 값). 모두 같으면 없다 */
    static Set<String> smallPaths(Map<String, Integer> sizes) {
        int max = sizes.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        Set<String> out = new LinkedHashSet<>();
        sizes.forEach((p, v) -> { if (v < max) out.add(p); });
        return out;
    }

    /** 글 길이가 가장 짧은 src 필러 count 개의 경로(크기 검사에 걸렸을 때 다시 쓸 필러) */
    static Set<String> smallestSrc(FillerDto filler, int count) {
        return devFiles(filler).stream().filter(f -> f.path().startsWith("src/") && f.content() != null)
                .sorted(java.util.Comparator.comparingInt(f -> f.content().length())).limit(count).map(DevDraftDto.FileDraft::path)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    /** 필러 중 src 클래스 파일의 글자 수들(필요한 클래스와 같은 종류끼리 순위를 본다) */
    static List<Integer> srcSizes(FillerDto filler) {
        return devFiles(filler).stream().filter(f -> f.path().startsWith("src/")).map(f -> f.content() == null ? 0 : f.content().length()).toList();
    }

    /** 파일마다 따로 부를 입력들(동시 호출용). 같은 시나리오·필요한 묶음 이름에 파일 하나씩만 만들게 한다. 헷갈리는 자료는 표시한다 */
    static List<String> inputs(BlueprintDto bp, int perFileChars, String feedback) {
        Map<String, Integer> chars = new LinkedHashMap<>();
        bp.fillers().forEach(f -> chars.put(f.path(), perFileChars));
        return inputs(bp, chars, feedback);
    }


    /**
     * 문서 종류별 분량 상한(DocKindService.limitOf)을 넘는 파일의 글자 수를 상한으로 줄이고, 줄인 만큼을 상한에 여유가 있는 파일에 나눈다
     * (자료 전체가 맥락 한도의 1.5배를 못 채우지 않게). 여유가 모자라면 그대로 둔다: 자료 전체 검사가 알린다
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
    /** 필러 모델이 요청한 글자 수 중 실제로 쓰는 비율(16a 비개발 배치: 요청 2700~4800자에 결과 1200~2500자). 처음 요청을 이 값으로 나눈다 */
    static final double FILLER_YIELD = 0.55;
    /** 기록 줄 하나의 글자 수 어림(기록 줄 개수로도 길이를 준다) */
    static final int RECORD_LINE_CHARS = 50;

    /** 필러 요청 글자 수가 종류별 상한(DocKindService.limitOf)에서 차지할 수 있는 최대 비율 */
    static final double REQUEST_CAP_RATIO = 0.90;

    /** 비개발 필러 문서 하나에 모델에게 요청하는 글자 수: 필요한 글자 수(want)를 수율로 나누되 종류 상한의 0.9배를 넘지 않는다 */

    static int requestChars(BlueprintDto bp, String path, int want) {
        DocKindService.Limit limit = path.endsWith(".pdf") ? DocKindService.limitOf(kindOf(bp, path)) : null;
        int asked = (int) Math.ceil(want / FILLER_YIELD / 100.0) * 100;
        // 요청은 종류별 상한의 90% 이하(19차: 요청 5225자에 실제 6259자가 나와 상한 5500자를 넘었다. 모델은 요청보다 길게 쓰기도 한다)
        return limit == null ? asked : Math.min((int) (limit.chars() * REQUEST_CAP_RATIO), asked);
    }
    /** 파일마다 분량이 다른 입력들(BIZ: BizLengthService) */
    static List<String> inputs(BlueprintDto bp, Map<String, Integer> requested, String feedback) {
        return inputs(bp, requested, feedback, null);
    }

    /** only: 이 경로의 파일만 입력을 만든다(null 이면 전부). 걸린 문서만 다시 쓸 때 쓴다 */
    static List<String> inputs(BlueprintDto bp, Map<String, Integer> requested, String feedback, Set<String> only) {
        return inputs(bp, requested, feedback, only, Set.of());
    }

    /** small: 이 경로의 코드 파일은 "정확히 N자 안팎, 최대 1.2N자"로만 쓰게 한다("N자 이상"은 큰 파일에만 쓴다: 둘이 섞이면 작은 파일도 길어진다) */
    static List<String> inputs(BlueprintDto bp, Map<String, Integer> requested, String feedback, Set<String> only, Set<String> small) {
        return inputs(bp, requested, feedback, only, small, true);
    }

    /** 덧붙이기용: 글자 수를 수율로 나눠 키우지 않고 준 값 그대로 요청한다(지금 글을 늘리는 요청은 이미 지금 길이에 더한 값이다) */
    static List<String> inputsExact(BlueprintDto bp, Map<String, Integer> requested, String feedback, Set<String> only) {
        return inputs(bp, requested, feedback, only, Set.of(), false);
    }

    private static List<String> inputs(BlueprintDto bp, Map<String, Integer> requested, String feedback, Set<String> only, Set<String> small, boolean yieldScaled) {
        Map<String, Integer> charsByPath = capByKind(bp, requested);
        List<String> out = new ArrayList<>();
        for (var f : bp.fillers()) {
            if (only != null && !only.contains(f.path())) continue;
            StringBuilder sb = new StringBuilder("[상황]\n").append(bp.scenario()).append("\n\n[만들 파일: 이 파일 하나만 만든다]\n");
            sb.append("- ").append(f.path()).append(": ").append(f.summary()).append('\n');
            if (f.confusingFlag()) {
                sb.append("\n[헷갈리는 자료] 이 파일은 과제와 같은 영역의 이름·내용으로 실제처럼 그럴듯하게 쓴다(예: 옛 정책, 지난 버전, 비슷한 기능의 다른 클래스). ")
                        .append("다만 어떤 규칙이 맞는지 결론짓지 않고, 필요한 파일의 로직을 대신 설명하거나 정답·판단 근거로 읽힐 문장·값은 쓰지 않는다.\n");
            }
            if (f.path().startsWith("src/")) appendForbidden(sb, bp);
            if (f.path().endsWith(".pdf")) sb.append('\n').append(DocKindService.promptFor(kindOf(bp, f.path()), DocKindService.cast(bp), f.path()));
            sb.append("\n[함께 있는 다른 파일의 이름(내용은 모름, 이 파일들을 부르거나 인용하지 않는다)]\n");
            for (String n : bp.neededFiles()) sb.append("- ").append(n).append('\n');
            for (var o : bp.fillers()) if (!o.path().equals(f.path())) sb.append("- ").append(o.path()).append('\n');
            int want = charsByPath.getOrDefault(f.path(), 800);
            if (f.path().endsWith(".csv")) {
                sb.append("\n[파일 하나의 분량] CSV 전체(머리글·쉼표·줄바꿈 포함)가 ").append(want).append("자 이하. 짧은 이름 하나와 숫자 3~4칸인 행이 약 35~40자이니 데이터 행은 ")
                        .append(Math.max(2, want / 40)).append("개 안팎. 글 칸은 30자 이하이고 메모·확인 기록 칸은 없다. 넘는 행은 코드가 잘라 낸다.\n");
                if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
                out.add(sb.toString());
                continue;
            }
            if (small.contains(f.path()) && f.path().startsWith("src/")) {
                sb.append("\n[파일 하나의 분량] 정확히 ").append(want).append("자 안팎의 작은 파일(최대 ").append((int) (want * 1.2)).append("자, 이보다 길게 쓰지 않는다). 필드 2개, 메서드 3개 이내\n");
                if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
                out.add(sb.toString());
                continue;
            }
            DocKindService.Limit limit = f.path().endsWith(".pdf") ? DocKindService.limitOf(kindOf(bp, f.path())) : null;
            if (f.path().endsWith(".pdf")) {
                int target = yieldScaled ? requestChars(bp, f.path(), want) : want;
                sb.append("\n[파일 하나의 분량] 본문을 ").append(target).append("자 안팎으로 쓴다(최종 ").append(want).append("자 이상이 필요하고 이보다 짧으면 다시 쓴다). 기록 줄(날짜가 든 문장, 표 행) 합쳐 약 ")
                        .append(Math.max(1, target / RECORD_LINE_CHARS)).append("개, 한 줄 약 ").append(RECORD_LINE_CHARS).append("자\n");
            } else {
                int target = want + want / 10;
                sb.append("\n[파일 하나의 분량] 한글·코드 합쳐 ").append(want).append("자 이상(모델은 보통 20% 짧게 쓴다: ").append(target).append("자를 목표로 쓰고, 이보다 짧으면 다시 쓴다)\n");
            }
            if (limit != null) {
                sb.append("[이 파일의 상한: 넘으면 거절되어 모든 파일을 다시 쓴다] 본문 ").append(limit.chars()).append("자 이하, 목록 줄(번호 줄, 가나다 줄, - 줄) ")
                        .append(Math.max(1, limit.items() - 2)).append("줄 이하(상한 ").append(limit.items()).append("줄에 딱 맞추지 말고 두 줄 여유), 문단과 목록 줄 하나는 300자 이하, 표 줄 전체(머리줄 포함) ")
                        .append(DocKindService.MAX_TABLE_ROWS).append("줄 이하. 분량이 모자라면 목록 줄을 늘리지 말고 날짜가 든 표 행이나 문단을 늘린다.\n");
            }
            if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
            out.add(sb.toString());
        }
        return out;
    }

    private static final Set<String> NOT_NAMES = Set.of("java", "md", "txt", "csv", "pdf");
    private static final Pattern DOTTED = Pattern.compile("[A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)+");
    private static final Pattern BIG_NUMBER = Pattern.compile("\\d[\\d,]*\\d");

    /**
     * 필러가 쓰지 않을 함정 기능의 이름들: 결함 위치(flaws.where)와 새로 만들 메서드(api 의 "추가:")에 나온 클래스·메서드 이름.
     * 필러는 결함을 모르는 단계이므로 이유나 답은 주지 않고 이름만 준다
     */
    static List<String> forbiddenNames(BlueprintDto bp) {
        Set<String> out = new LinkedHashSet<>();
        List<String> sources = new ArrayList<>();
        if (bp.flaws() != null) bp.flaws().stream().filter(Objects::nonNull).forEach(x -> sources.add(x.where()));
        if (bp.api() != null) bp.api().stream().filter(a -> a != null && a.startsWith("추가")).forEach(sources::add);
        for (String s : sources) {
            if (s == null) continue;
            Matcher m = DOTTED.matcher(s);
            while (m.find()) for (String seg : m.group().split("\\.")) if (seg.length() >= 3 && !NOT_NAMES.contains(seg.toLowerCase(Locale.ROOT))) out.add(seg);
        }
        return new ArrayList<>(out);
    }

    /** 필러가 쓰지 않을 상수 값들: 결함 근거 사실(flaws.evidence)에 나온 두 자리 이상 숫자(금액, 등급 기준 등). 사실 문장은 응시자 자료에 이미 있다 */
    static List<String> forbiddenValues(BlueprintDto bp) {
        Set<String> out = new LinkedHashSet<>();
        if (bp.flaws() != null) {
            for (var x : bp.flaws()) {
                if (x == null || x.evidence() == null) continue;
                Matcher m = BIG_NUMBER.matcher(x.evidence());
                while (m.find()) out.add(m.group());
            }
        }
        return new ArrayList<>(out);
    }

    private static void appendForbidden(StringBuilder sb, BlueprintDto bp) {
        List<String> names = forbiddenNames(bp), values = forbiddenValues(bp);
        if (names.isEmpty() && values.isEmpty()) return;
        sb.append("\n[이 파일에 쓰지 않을 것] 이 서비스의 다른 파일이 맡는 기능이다. 아래 이름의 클래스·메서드·필드를 만들거나 부르지 않고, ")
                .append("이 기능의 계산(금액 나누기·배분·반올림·절사, 등급·기간·한도 판정)과 기준 상수를 이 파일에 쓰지 않는다.\n");
        if (!names.isEmpty()) sb.append("- 이름: ").append(String.join(", ", names)).append('\n');
        if (!values.isEmpty()) sb.append("- 코드에 상수나 리터럴로 쓰지 않을 값: ").append(String.join(", ", values)).append('\n');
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

    private static final java.util.regex.Pattern TOTAL_ROW = java.util.regex.Pattern.compile("^[*]*(합계|총계|소계|총합|계)[*]*$");

    /**
     * 관련 적은 문서의 표 줄(머리줄 포함, 구분줄 제외)이 DocKindService.MAX_TABLE_ROWS 를 넘으면 코드로 맞춘다(다시 쓰지 않는다).
     * 뒤쪽 표부터 데이터 줄을 끝에서 잘라 내고, 표마다 머리줄과 데이터 2줄은 남긴다. 합계·소계 줄이 든 표는 잘라 내면 합이 맞지 않으므로 그 줄도 함께 뺀다.
     * 표가 아닌 글은 그대로 둔다
     */
    static String trimTables(String content) {
        List<String> lines = new ArrayList<>(List.of(content.replace("\r\n", "\n").split("\n", -1)));
        List<int[]> blocks = new ArrayList<>(); // [시작, 끝) 연속한 표 줄
        int rows = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).strip().startsWith("|")) continue;
            int start = i;
            while (i < lines.size() && lines.get(i).strip().startsWith("|")) {
                if (!lines.get(i).contains("---")) rows++;
                i++;
            }
            blocks.add(new int[] {start, i});
            i--;
        }
        int excess = rows - DocKindService.MAX_TABLE_ROWS;
        if (excess <= 0) return content;
        for (int b = blocks.size() - 1; b >= 0 && excess > 0; b--) {
            int[] blk = blocks.get(b);
            List<Integer> data = new ArrayList<>(); // 머리줄 뒤의 데이터 줄 번호
            boolean header = true;
            for (int i = blk[0]; i < blk[1]; i++) {
                if (lines.get(i).contains("---")) continue;
                if (header) { header = false; continue; }
                data.add(i);
            }
            int room = data.size() - 2;
            if (room <= 0) continue;
            List<Integer> drop = new ArrayList<>();
            for (int i : data) if (TOTAL_ROW.matcher(PdfMarkdownService.cells(lines.get(i)).getFirst()).matches()) drop.add(i);
            for (int k = data.size() - 1; k >= 0 && drop.size() < Math.min(excess, room); k--) if (!drop.contains(data.get(k))) drop.add(data.get(k));
            drop = drop.stream().limit(Math.max(room, 0)).sorted().toList();
            for (int k = drop.size() - 1; k >= 0; k--) lines.remove((int) drop.get(k));
            excess -= drop.size();
        }
        return String.join("\n", lines);
    }

    /** 컴파일 오류 문구에 이름이 나온 필러 파일 경로들(문구가 필러 경로를 하나도 안 가리키면 빈 집합) */
    static Set<String> pathsNamedIn(FillerDto f, String problem) {
        Set<String> out = new LinkedHashSet<>();
        if (problem == null) return out;
        for (var file : devFiles(f)) if (file.path() != null && problem.contains(file.path())) out.add(file.path());
        return out;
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
     * BIZ: 관련 적은 문서·CSV 를 뺀 과제(필요한 자료만). 관련 적은 자료는 따로 점검(FILLER 품질 게이트)하므로 답 노출·정답 키·일관성·풀이 점검은 이것만 읽는다.
     * 자료 글자의 약 3/4 이 관련 적은 자료라 점검 입력이 크게 준다
     */
    static BizDraftDto withoutFillers(BizDraftDto d, BlueprintDto bp) {
        if (d == null || bp == null || bp.fillers() == null || bp.fillers().isEmpty()) return d;
        Set<String> skip = new LinkedHashSet<>();
        bp.fillers().forEach(f -> skip.add(f.path()));
        List<BizDraftDto.DocDraft> docs = d.documents() == null ? null : d.documents().stream().filter(x -> !skip.contains(x.path())).toList();
        List<DevDraftDto.FileDraft> csvs = d.csvFiles() == null ? null : d.csvFiles().stream().filter(x -> !skip.contains(x.path())).toList();
        return new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.followUps(), docs, csvs, d.checklist(), d.trap(),
                d.questions(), d.difficulty(), d.competencies(), d.trapKeywords(), d.judgmentPoints(), d.hiddenFlaws(), d.deliverable());
    }

    /** 설계도가 정한 파일 중 .pdf 는 표 줄을 코드로 맞춘다(trimTables). 나머지는 그대로 */
    static FillerDto tablesTrimmed(FillerDto f) {
        if (f == null || f.files() == null) return f;
        return new FillerDto(f.files().stream().map(x -> x.path().endsWith(".pdf") ? new DevDraftDto.FileDraft(x.path(), trimTables(x.content())) : x).toList());
    }

    /**
     * 관련 적은 CSV 를 코드로 맞춘다: 글 칸이 30자를 넘는 행을 빼고, 전체가 상한(chars 의 경로별 값)을 넘으면 데이터 행을 끝에서 잘라 낸다(머리글과 데이터 2행은 남긴다).
     * 이렇게 하면 관련 적은 CSV 크기 때문에 설계도부터 다시 만들 일이 없다
     */
    static FillerDto csvTrimmed(FillerDto f, Map<String, Integer> chars) {
        if (f == null || f.files() == null) return f;
        return new FillerDto(f.files().stream().map(x -> x.path().endsWith(".csv") && chars.containsKey(x.path())
                ? new DevDraftDto.FileDraft(x.path(), trimCsv(x.content(), chars.get(x.path()))) : x).toList());
    }

    static String trimCsv(String content, int maxChars) {
        List<String> lines = new ArrayList<>(List.of(content.replace("\r\n", "\n").split("\n", -1)));
        while (!lines.isEmpty() && lines.getLast().isBlank()) lines.removeLast();
        if (lines.size() < 2) return content;
        List<String> kept = new ArrayList<>();
        kept.add(lines.getFirst());
        for (String row : lines.subList(1, lines.size())) {
            boolean longCell = java.util.Arrays.stream(row.split(",", -1)).map(String::strip).anyMatch(c -> c.length() > BizCheckService.CSV_CELL_MAX && !c.matches("[\\d.\\-]+"));
            if (!longCell) kept.add(row);
        }
        while (kept.size() > 3 && String.join("\n", kept).length() + 1 > maxChars) kept.removeLast();
        return String.join("\n", kept) + "\n";
    }

    /**
     * 실패한 검사가 가리키는 관련 적은 문서의 경로. 검사 설명에 문서 제목("제목: …")이 있거나, 설명에 인용된 문장이 그 문서 글에 있으면 그 문서다.
     * 가리키는 문서를 하나도 못 찾으면 빈 집합(전부 다시 쓴다)
     */
    static Set<String> flaggedPaths(FillerDto filler, List<com.pair.domain.taskgen.dto.GenCheckResultDto> failed) {
        Set<String> out = new LinkedHashSet<>();
        for (var f : nz(filler == null ? null : filler.files())) {
            String title = f.path().contains(".") ? BizCheckService.titleOf(f.path()) : f.path();
            for (var c : failed) {
                String detail = c.detail() == null ? "" : c.detail();
                boolean named = detail.contains(title + ": ");
                boolean quoted = !named && java.util.Arrays.stream(detail.replaceFirst("^.*?[)]: ", "").split(" / ")).map(String::strip).anyMatch(q -> q.length() >= 12 && f.content().contains(q));
                if (named || quoted) out.add(f.path());
            }
        }
        return out;
    }

    /** 설계도에 있는데 만들어지지 않은(빈 응답으로 버려진) 관련 적은 파일. 다시 쓸 때 걸린 문서와 함께 꼭 다시 부른다 */
    static Set<String> missingPaths(FillerDto filler, BlueprintDto bp) {
        Set<String> have = new LinkedHashSet<>();
        nz(filler == null ? null : filler.files()).forEach(x -> have.add(x.path()));
        Set<String> out = new LinkedHashSet<>();
        nz(bp.fillers()).forEach(f -> { if (!have.contains(f.path())) out.add(f.path()); });
        return out;
    }

    /** 다시 쓴 파일(fresh)로 바꾸고 나머지는 이전(before) 것을 그대로 둔다. 순서는 설계도 순서 */
    static FillerDto replaced(FillerDto before, FillerDto fresh, BlueprintDto bp) {
        Map<String, DevDraftDto.FileDraft> byPath = new LinkedHashMap<>();
        nz(before == null ? null : before.files()).forEach(x -> byPath.put(x.path(), x));
        nz(fresh == null ? null : fresh.files()).forEach(x -> byPath.put(x.path(), x));
        List<DevDraftDto.FileDraft> out = new ArrayList<>();
        bp.fillers().forEach(f -> { if (byPath.containsKey(f.path())) out.add(byPath.get(f.path())); });
        return new FillerDto(out);
    }

    /** 이미 덧붙여 길어진 문서(existing 이 기본 요청 asked 보다 큼)를 다시 쓸 때 요청에 넣는 "이 길이 유지" 문장. 그렇지 않으면 빈 글 */
    static String keepLengthNote(int existing, int asked) {
        if (existing <= asked) return "";
        return "\n[이 파일은 지금 약 " + existing + "자다. 다시 쓰되 이 길이(" + existing + "자 이상)를 유지한다. 짧아지면 다시 쓴다]\n";
    }

    /** 파일 하나의 글자 수(PDF 는 표시 기호를 뺀 본문, 나머지는 글 전체) */
    static int lengthOf(DevDraftDto.FileDraft f) {
        if (f == null || f.content() == null) return 0;
        return f.path().endsWith(".pdf") ? PdfMarkdownService.plain(f.content()).length() : f.content().length();
    }

    /** 필러 전체의 글자 수 */
    static int totalLength(FillerDto f) {
        return devFiles(f).stream().mapToInt(FillerService::lengthOf).sum();
    }

    /**
     * 덧붙인 결과(after)를 파일마다 이전(before)보다 길 때만 받는다. 짧아졌거나 없는 파일은 이전 글을 그대로 둔다
     * (덧붙이려다 합계가 줄던 일: 모델이 늘리라고 한 글을 오히려 짧게 내거나, 다듬기가 줄였다)
     */
    static FillerDto longerOnly(FillerDto before, FillerDto after, BlueprintDto bp) {
        Map<String, DevDraftDto.FileDraft> old = new LinkedHashMap<>();
        devFiles(before).forEach(x -> old.put(x.path(), x));
        Map<String, DevDraftDto.FileDraft> kept = new LinkedHashMap<>(old);
        for (var x : devFiles(after)) {
            DevDraftDto.FileDraft prev = old.get(x.path());
            if (prev == null || lengthOf(x) > lengthOf(prev)) kept.put(x.path(), x);
        }
        List<DevDraftDto.FileDraft> out = new ArrayList<>();
        bp.fillers().forEach(f -> { if (kept.containsKey(f.path())) out.add(kept.get(f.path())); });
        return new FillerDto(out);
    }

    /** BIZ: .csv 는 그대로 */
    static List<DevDraftDto.FileDraft> bizCsvs(FillerDto f) {
        return devFiles(f).stream().filter(x -> x.path().endsWith(".csv")).toList();
    }
}
