package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.taskgen.dto.BizAnswerDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 3단계(BIZ) 문항 글: 입력 만들기, 결과 확인, 정답 쪽과의 조립. 문항 글 단계는 결함을 모른다(설계 3장):
 * 사례의 "구할 값"과 보기 후보만 받고, 기대 결과·근거·결함·함정 결론은 받지 않는다. 정답 보기는 코드가 사례의 기대 결과로 정한다.
 * 객관식 보기는 문항 글 단계가 쓴 것을 쓰지 않고 설계도 보기 후보를 코드가 섞어 그대로 넣는다
 */
final class BizQuestionService {

    static final String CHECK = "문항 글이 설계도의 문항·보기와 같음";
    private static final Pattern NUM = Pattern.compile("(\\d+)");

    private BizQuestionService() {}

    /** 같은 답을 다르게 묻는 문항(어디 / 몇 개)을 가를 때 빼는 말 */
    private static final Set<String> ASK_STOP = Set.of("어디", "무엇", "어느", "어떤", "누구", "몇", "얼마", "개수", "건수", "모두", "전체", "경우", "기준", "때문", "정한", "하는", "있는", "통해");
    private static final Pattern COUNT_ASK = Pattern.compile("몇|개수|건수|수는|얼마나 많");
    private static final Pattern WHICH_ASK = Pattern.compile("어디|어느|무엇|어떤|누구|이름|목록");
    private static final Pattern PART_SPLIT = Pattern.compile("\\s*[,·/、]\\s*|\\s및\\s|(?<=[가-힣])[와과]\\s+(?=[가-힣])");
    private static final Pattern UNIT_TAIL = Pattern.compile("[0-9.,]+\\s*([^0-9.,\\s]*)$");

    /** 보기 한 개의 항목 수(쉼표·가운뎃점·"와/과"로 이은 이름의 수) */
    static int parts(String choice) {
        return choice == null || choice.isBlank() ? 0 : PART_SPLIT.split(choice.strip()).length;
    }

    /** 보기 한 개의 형식 표시: 숫자면 뒤에 붙은 단위("개", "원", "%"), 숫자가 아니면 "글" */
    static String unitOf(String choice) {
        String s = choice == null ? "" : choice.strip();
        Matcher m = UNIT_TAIL.matcher(s);
        return m.find() ? m.group(1) : "글";
    }

    /**
     * 객관식 보기 모양 문제: 정답만 항목 수·단위·길이가 다르면 모양으로 정답이 드러난다(다른 보기는 모두 두 모임인데 정답만 한 모임 등). 없으면 null
     */
    static String choiceShapeProblem(BlueprintDto.Case c) {
        List<String> choices = nz(c.choices());
        int idx = choices.size() < 3 ? -1 : correctIndex(choices, c.expected());
        if (idx < 0) return null;
        List<String> others = new ArrayList<>(choices);
        String right = others.remove(idx);
        Set<Integer> otherParts = new java.util.LinkedHashSet<>();
        Set<String> otherUnits = new java.util.LinkedHashSet<>();
        int minLen = Integer.MAX_VALUE, maxLen = 0;
        for (String o : others) {
            otherParts.add(parts(o));
            otherUnits.add(unitOf(o));
            minLen = Math.min(minLen, o.strip().length());
            maxLen = Math.max(maxLen, o.strip().length());
        }
        if (otherParts.size() == 1 && !otherParts.contains(parts(right))) {
            return c.name() + " 보기 모양: 정답만 항목이 " + parts(right) + "개이고 오답은 모두 " + otherParts.iterator().next() + "개입니다(보기마다 항목 수를 같게)";
        }
        if (otherUnits.size() == 1 && !otherUnits.contains(unitOf(right))) {
            return c.name() + " 보기 모양: 정답만 단위·형식이 \"" + unitOf(right) + "\"이고 오답은 모두 \"" + otherUnits.iterator().next() + "\"입니다(보기마다 단위·형식을 같게)";
        }
        int len = right.strip().length();
        boolean text = otherUnits.contains("글");
        if (text && len >= 6 && (len > maxLen * 1.8 + 2 || len * 1.8 + 2 < minLen)) {
            return c.name() + " 보기 모양: 정답만 길이가 " + len + "자이고 오답은 " + minLen + "~" + maxLen + "자입니다(보기마다 길이를 비슷하게)";
        }
        return null;
    }

    static Set<String> askWords(String ask) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (String w : String.valueOf(ask).split("[^가-힣A-Za-z0-9]+")) {
            String t = w.replaceFirst("(은|는|이|가|을|를|의|에|도|로|와|과)$", "");
            if (t.length() >= 2 && !ASK_STOP.contains(t)) out.add(t);
        }
        return out;
    }

    /** 같은 답을 다르게 묻는 문항 쌍(하나는 "어디/무엇", 하나는 "몇 개"인데 같은 대상을 묻고 개수가 앞 답의 항목 수와 같음). 없으면 빈 목록 */
    static List<String> sameAnswerProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        List<BlueprintDto.Case> cs = ordered(b);
        for (int i = 0; i < cs.size(); i++) {
            for (int j = i + 1; j < cs.size(); j++) {
                BlueprintDto.Case x = cs.get(i), y = cs.get(j);
                BlueprintDto.Case which = WHICH_ASK.matcher(String.valueOf(x.ask())).find() && COUNT_ASK.matcher(String.valueOf(y.ask())).find() ? x
                        : WHICH_ASK.matcher(String.valueOf(y.ask())).find() && COUNT_ASK.matcher(String.valueOf(x.ask())).find() ? y : null;
                if (which == null) continue;
                BlueprintDto.Case count = which == x ? y : x;
                Set<String> shared = new java.util.LinkedHashSet<>(askWords(x.ask()));
                shared.retainAll(askWords(y.ask()));
                // 개수 답이 목록 답의 항목 수(또는 표 행에서 그 나머지 수)일 때만 한쪽 답이 다른 쪽을 알려 준다.
                // 낱말만 겹치는 것("이번 분기 교체 실적 미달 지점은 어디" / "이번 분기 교체 장비는 몇 개")은 다른 값을 묻는다(2026-12-02 branch-safety 3번 오탐)
                if (!shared.isEmpty() && countFromList(b, which, count)) {
                    bad.add(x.name() + "와 " + y.name() + " 가 같은 답을 다르게 묻습니다(\"어디\"와 \"몇 개\"로 같은 대상: " + String.join(", ", shared) + "). 하나는 다른 값(비교·합계·판단)을 묻도록 바꾸세요");
                }
            }
        }
        return bad;
    }

    /** 개수 문항의 답이 목록 문항 답의 항목 수이거나, 어느 표의 행 수에서 그 항목 수를 뺀 수인가 */
    static boolean countFromList(BlueprintDto b, BlueprintDto.Case which, BlueprintDto.Case count) {
        String e = String.valueOf(count.expected()).strip();
        if (!e.matches("\\d+\\s*[가-힣]{0,2}")) return false; // "2", "2곳", "3개"
        int n = number(e);
        int items = parts(which.expected());
        return n == items || nz(b.tables()).stream().anyMatch(t -> nz(t.rows()).size() - items == n);
    }

    /** 객관식 사례: 보기 후보가 있는 사례 */
    static boolean single(BlueprintDto.Case c) {
        return c.choices() != null && !c.choices().isEmpty();
    }

    static int number(String name) {
        Matcher m = NUM.matcher(name == null ? "" : name);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /**
     * 판단 지점 사례인가: judgment 표시가 있고 설계도의 판단 지점(judgments)과 1:1 로 이어질 때만(구할 값이 판단 지점의 질문과 같거나, 보기가 그 선택지와 둘 이상 같다).
     * 결론·사실 문항은 judgment 가 true 라고 적혀 있어도 판단 지점으로 보지 않는다
     */
    static boolean isJudgment(BlueprintDto b, BlueprintDto.Case c) {
        if (!c.judgment()) return false;
        for (var j : b.judgments()) {
            if (c.ask() != null && !c.ask().isBlank() && GenTextService.norm(j.question()).equals(GenTextService.norm(c.ask()))) return true;
            long same = j.options().stream().filter(o -> nz(c.choices()).stream().anyMatch(ch -> GenTextService.norm(ch).equals(GenTextService.norm(o.text())))).count();
            if (same >= 2) return true;
        }
        return false;
    }

    /** 사례를 문항 번호 순으로(판단 지점 사례는 문항이 아니라 기획안에서 채점하므로 뺀다) */
    static List<BlueprintDto.Case> ordered(BlueprintDto b) {
        return b.cases().stream().filter(c -> !isJudgment(b, c)).sorted(Comparator.comparingInt(c -> number(c.name()))).toList();
    }

    /** 객관식 사례별 보기 순서: 설계도 보기 후보를 과제 코드로 정한 순서로 섞는다(같은 설계도면 늘 같은 순서) */
    static java.util.Map<String, List<String>> shuffledChoices(BlueprintDto b) {
        java.util.Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        Random random = new Random(String.valueOf(b.code()).hashCode());
        for (var c : ordered(b)) {
            if (!single(c)) continue;
            List<String> mixed = new ArrayList<>(c.choices());
            Collections.shuffle(mixed, random);
            out.put(c.name(), mixed);
        }
        return out;
    }

    /** 문항 글 단계 입력. 결함·근거·기대 결과·함정 결론은 넣지 않는다. feedback 은 다시 쓸 때 붙는다 */
    static String input(BlueprintDto b, String visibleText, String feedback) {
        StringBuilder sb = new StringBuilder("상황: ").append(b.scenario()).append("\n[응시자에게 보이는 글]\n").append(visibleText).append('\n');
        sb.append("[자료]\n");
        b.docs().forEach(d -> sb.append("- ").append(d.path()).append(" (").append(d.role()).append(")\n"));
        b.tables().forEach(t -> sb.append("- ").append(t.path()).append(" 열: ").append(String.join(", ", t.columns())).append('\n'));
        sb.append("[문항 목록]\n");
        var shuffled = shuffledChoices(b);
        for (var c : ordered(b)) {
            sb.append("- ").append(c.name()).append(" | ");
            if (single(c)) {
                List<String> mixed = shuffled.get(c.name());
                sb.append("객관식 | 구할 값: ").append(c.ask()).append(" | 보기 후보: ").append(String.join(" / ", mixed));
            } else {
                sb.append("단답형(숫자 하나) | 구할 값: ").append(c.ask());
            }
            sb.append('\n');
        }
        if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
        return sb.toString();
    }

    /** 문항 글이 설계도의 문항을 모두 썼는지: id 가 사례와 같고 문구가 있음. 보기는 코드가 설계도 후보로 넣으므로 보지 않는다 */
    static GenCheckResultDto check(BlueprintDto b, BizQuestionsDto q) {
        List<String> bad = new ArrayList<>();
        List<BizQuestionsDto.Question> qs = q == null ? List.of() : nz(q.questions());
        for (var c : ordered(b)) {
            var found = qs.stream().filter(x -> x != null && c.name() != null && c.name().equals(x.id())).findFirst().orElse(null);
            if (found == null) {
                bad.add(c.name() + " 문항이 없음");
                continue;
            }
            if (found.content() == null || found.content().isBlank()) bad.add(c.name() + " 문구가 비어 있음");
        }
        long extra = qs.stream().filter(x -> x != null && ordered(b).stream().noneMatch(c -> c.name() != null && c.name().equals(x.id()))).count();
        if (extra > 0) bad.add("설계도에 없는 문항 " + extra + "개");
        return bad.isEmpty() ? new GenCheckResultDto(CHECK, true, "문항 " + ordered(b).size() + "개가 설계도와 같습니다.")
                : new GenCheckResultDto(CHECK, false, String.join(" / ", bad));
    }

    /**
     * 정답 보기 하나를 고른다(없으면 -1). 글이 같은 보기 > 한쪽이 다른 쪽을 담은 보기 중 길이 차가 가장 작은 것 > 숫자만 적힌 보기끼리 같은 값.
     * 숫자 하나가 겹친다고 여러 보기를 정답으로 표시하지 않는다(객관식은 정답 보기가 정확히 1개)
     */
    static int correctIndex(List<String> choices, String expected) {
        String want = GenTextService.norm(expected);
        for (int i = 0; i < choices.size(); i++) if (GenTextService.norm(choices.get(i)).equals(want)) return i;
        int best = -1, bestGap = Integer.MAX_VALUE;
        for (int i = 0; i < choices.size(); i++) {
            String have = GenTextService.norm(choices.get(i));
            int gap = Math.abs(have.length() - want.length());
            if (want.length() >= 4 && (have.contains(want) || want.contains(have)) && gap < bestGap) {
                best = i;
                bestGap = gap;
            }
        }
        if (best >= 0) return best;
        if (bare(expected)) for (int i = 0; i < choices.size(); i++) if (bare(choices.get(i)) && ValueService.same(choices.get(i), expected)) return i;
        return -1;
    }

    /** 숫자와 단위 글자만 있는 글(문장이 아님) */
    private static boolean bare(String s) {
        return s != null && ValueService.plain(s).matches("-?\\d+(\\.\\d+)?");
    }

    private static final Pattern CALC_CSV = Pattern.compile("v\\(\\s*\"([^\"]+)\"");

    /** 사례 하나의 근거가 되는 사실 문장들: 사례의 basis 와, caughtBy 가 이 사례인 결함의 evidence (설계도 사실에서 place 가 문서인 것만 위치를 가진다) */
    private static List<BlueprintDto.Fact> basisFacts(BlueprintDto b, BlueprintDto.Case c, String calc) {
        Set<String> wanted = new java.util.LinkedHashSet<>();
        wanted.add(GenTextService.norm(c.basis()));
        // 이 문항의 답을 바꾸는 함정(caughtBy, 같은 근거, 오답 보기)의 근거 문서가 빠지면 검수 화면의 근거 쪽이 모자란다
        for (var f : nz(b.flaws())) {
            if (BizBlueprintService.trapQuestionNames(b, f).contains(c.name())) wanted.add(GenTextService.norm(f.evidence()));
        }
        wanted.remove("");
        // 계산에 쓰인 문서 값: 문항 상황과 검산식의 숫자 중 CSV 칸이 아닌 값(기준·상한·지난 합계)이 든 사실의 문서
        Set<String> used = new java.util.LinkedHashSet<>(BizBlueprintService.valueNumbers(c.situation()));
        Set<String> literals = calc == null ? Set.of() : calcLiterals(calc);
        used.addAll(literals);
        used.removeAll(BizNumbersService.tableNumbers(b));
        // 검산식에 직접 적힌 숫자는 CSV 에서 읽은 값이 아니라 문서에서 가져온 기준·상한이다(표에 같은 숫자가 있어도 문서가 근거: festival Q2153 대조서 빠짐)
        used.addAll(literals);
        used.removeIf(n -> n.length() < 2 && !n.contains("."));
        List<BlueprintDto.Fact> out = new ArrayList<>();
        for (var f : nz(b.facts())) {
            if (f.place() == null || BlueprintService.DESCRIPTION.equals(f.place())) continue;
            boolean usesValue = !used.isEmpty() && BizBlueprintService.valueNumbers(f.text()).stream().anyMatch(used::contains);
            if (wanted.contains(GenTextService.norm(f.text())) || usesValue) out.add(f);
        }
        return out;
    }

    private static final Pattern CALC_QUOTED = Pattern.compile("\"[^\"]*\"");

    /** 검산식에 직접 적힌 값 숫자(따옴표 안 파일·열 이름, 10의 거듭제곱 단위 100·1000, round 자릿수 같은 한 자리 숫자는 뺀다) */
    static Set<String> calcLiterals(String calc) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (String n : BizBlueprintService.valueNumbers(CALC_QUOTED.matcher(calc).replaceAll(" "))) {
            boolean unit = n.matches("10+");
            if (!unit && (n.length() >= 3 || n.contains("."))) out.add(n);
        }
        return out;
    }

    /** 검산식이 읽는 CSV 경로를 실제 표 경로로 맞춘다(띄어쓰기, 자료/ 앞부분, 확장자 차이). 표에 없으면 적힌 그대로 */
    private static String tablePath(BlueprintDto b, String written) {
        String real = TaskAssemblyService.resolvePath(written, nz(b.tables()).stream().map(BlueprintDto.Table::path).toList());
        return real == null ? written : real;
    }

    /** 검산식이 없는 문항(객관식)이 읽는 표: 문항 상황·질문에 열 이름이나 표 이름이 나오는 표, 없으면 null */
    private static List<String> tablesNamedIn(BlueprintDto b, BlueprintDto.Case c) {
        String text = GenTextService.squash(String.valueOf(c.situation()) + " " + String.valueOf(c.ask()));
        List<String> out = new ArrayList<>();
        for (var t : nz(b.tables())) {
            String name = GenTextService.squash(BizCheckService.titleOf(t.path()));
            boolean named = !name.isEmpty() && text.contains(name);
            boolean column = nz(t.columns()).stream().map(GenTextService::squash).anyMatch(col -> col.length() >= 2 && text.contains(col));
            if (named || column) out.add(t.path());
        }
        return out;
    }

    /** 설계도 단계 검사: 문항마다 근거 파일이 서로 다른 2개 이상이어야 한다(근거 사실이 놓인 문서 + 숫자표 1개). 근거 사실이 문서 자리에 있지 않으면(설명 자리, 없는 문서) 근거를 정할 수 없다 */
    static List<String> sourceProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        boolean csv = !nz(b.tables()).isEmpty();
        for (var c : ordered(b)) {
            Set<String> paths = new java.util.LinkedHashSet<>();
            basisFacts(b, c, null).forEach(f -> paths.add(f.place()));
            if (csv) paths.add("CSV"); // 근거가 한 문서뿐이면 문항의 숫자가 나온 첫 표를 더한다(sourcesOf)
            if (paths.size() < 2) {
                bad.add("문항 " + c.name() + " 의 근거가 서로 다른 자료 2개 이상이어야 합니다(지금 " + paths.size() + "개). 문항 근거는 사례 basis 사실과 그 사례를 caughtBy 로 가진 결함의 evidence 사실이 있는 문서에서 코드가 정하니, "
                        + "근거 사실이 문서에 있고 숫자표가 1개 이상 있게 하세요");
            }
        }
        return bad;
    }

    /** 문항 근거(sources)를 코드가 정한다: 근거 사실이 있는 문서(쪽은 그 문장이 들어간 쪽, 못 찾으면 1쪽)와 단답형 검산식이 읽는 CSV */
    static List<BizDraftDto.Source> sourcesOf(BlueprintDto b, BlueprintDto.Case c, BizWritingDto w, String calc) {
        java.util.Map<String, Set<Integer>> pages = new java.util.LinkedHashMap<>();
        for (var f : basisFacts(b, c, calc)) {
            Set<Integer> found = pages.computeIfAbsent(f.place(), k -> new java.util.TreeSet<>());
            var doc = w == null ? null : nz(w.documents()).stream().filter(d -> f.place().equals(d.path())).findFirst().orElse(null);
            String want = GenTextService.norm(f.text());
            if (doc != null) {
                for (int i = 0; i < nz(doc.pages()).size(); i++) if (GenTextService.norm(doc.pages().get(i)).contains(want)) found.add(i + 1);
            }
        }
        List<BizDraftDto.Source> out = new ArrayList<>();
        pages.forEach((path, nums) -> out.add(new BizDraftDto.Source(path, nums.isEmpty() ? "1" : nums.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")))));
        if (calc != null) {
            Matcher m = CALC_CSV.matcher(calc);
            while (m.find()) {
                String path = tablePath(b, m.group(1));
                if (out.stream().noneMatch(s -> s.path().equals(path))) out.add(new BizDraftDto.Source(path, ""));
            }
        } else {
            for (String path : tablesNamedIn(b, c)) if (out.stream().noneMatch(s -> s.path().equals(path))) out.add(new BizDraftDto.Source(path, ""));
        }
        // 근거가 한 자료뿐이면 문항 숫자가 나온 첫 표를 더한다(객관식은 검산식이 없다)
        if (out.size() < 2 && !nz(b.tables()).isEmpty() && out.stream().noneMatch(s -> s.path().equals(b.tables().getFirst().path()))) {
            out.add(new BizDraftDto.Source(b.tables().getFirst().path(), ""));
        }
        return out;
    }

    /**
     * 문항 글(3단계)과 정답 키(4단계)를 합친다. 문항 종류는 사례에서(보기 후보가 있으면 객관식).
     * 기계적 수정: 정답 키의 값은 단위 글자와 쉼표를 떼 숫자만 남기고, 객관식 보기는 설계도 후보를 섞은 것, 정답 보기는 사례의 기대 결과와 가장 같은 보기 하나로 정한다.
     * 문항 근거(sources)는 코드가 정한다(sourcesOf). w 는 쪽을 찾을 문서 글(없으면 1쪽). 판단 지점 사례는 문항으로 만들지 않는다
     */
    static List<BizDraftDto.QuestionDraft> assemble(BlueprintDto b, BizQuestionsDto q, BizAnswerDto a, BizWritingDto w) {
        List<BizDraftDto.QuestionDraft> out = new ArrayList<>();
        List<BizQuestionsDto.Question> texts = q == null ? List.of() : nz(q.questions());
        List<BizAnswerDto.Key> keys = a == null ? List.of() : nz(a.keys());
        var shuffled = shuffledChoices(b);
        for (var c : ordered(b)) {
            var text = texts.stream().filter(x -> x != null && c.name().equals(x.id())).findFirst().orElse(null);
            var key = keys.stream().filter(x -> x != null && c.name().equals(x.id())).findFirst().orElse(null);
            if (text == null) continue;
            if (single(c)) {
                List<BizDraftDto.Source> sources = sourcesOf(b, c, w, null);
                List<String> given = shuffled.get(c.name());
                int right = correctIndex(given, c.expected());
                List<BizDraftDto.Choice> choices = new ArrayList<>();
                for (int i = 0; i < given.size(); i++) choices.add(new BizDraftDto.Choice(given.get(i), i == right));
                out.add(new BizDraftDto.QuestionDraft(BizDraftDto.Type.SINGLE, text.content(), choices, List.of(), "", sources, List.of()));
            } else {
                List<String> accepted = key == null || key.accepted() == null || key.accepted().isEmpty() ? List.of(c.expected()) : key.accepted();
                String calc = key == null || key.calc() == null ? "" : key.calc();
                out.add(new BizDraftDto.QuestionDraft(BizDraftDto.Type.SHORT, text.content(), List.of(), accepted.stream().map(ValueService::plain).toList(),
                        calc, sourcesOf(b, c, w, calc),
                        key == null ? List.of() : nz(key.commonWrongAnswers())));
            }
        }
        return out;
    }
}
