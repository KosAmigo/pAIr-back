package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.blank;
import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto.Artifact;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 출력 비교형 DEV 과제의 업무 자료(좋은_과제_기준.md 5장 개발: 업무 자료는 현업 저장소처럼, 결함 근거는 서로 다른 자료 2개 이상, 헷갈리는 자료 1개 이상).
 * 고정 이름의 메모 파일 하나(NOTES.md) 대신 과제마다 2~3가지 형태(이슈, 로그, 데이터, 정책 문서, 회의록, 변경 이력)를 코드가 고르고,
 * 설계도가 그 형태로 자료 3~4개(artifacts: 경로·형태·역할)를 정한다. 사실(facts.place)은 그 자료 경로를 가리킨다. 모델을 부르지 않는다
 */
final class ArtifactService {

    static final String ISSUE = "ISSUE";
    static final String LOG = "LOG";
    static final String DATA_CSV = "DATA_CSV";
    static final String POLICY_DOC = "POLICY_DOC";
    static final String MEETING = "MEETING";
    static final String CHANGELOG = "CHANGELOG";

    static final String EVIDENCE = "EVIDENCE";
    static final String CONFUSING = "CONFUSING";
    static final String BACKGROUND = "BACKGROUND";

    static final int MIN_ARTIFACTS = 3;
    static final int MAX_ARTIFACTS = 4;
    /** 근거 자료(EVIDENCE) 최소 개수: 결함 근거가 서로 다른 자료 2개 이상에 나뉘어야 해서 */
    static final int MIN_EVIDENCE = 2;

    /** 작성 결과 검사 이름(실패하면 작성 단계만 다시) */
    static final String WRITTEN_CHECK = "업무 자료 형태와 사실";

    /** 형태 이름 → 경로 모양 */
    private static final Map<String, Pattern> PATHS = new LinkedHashMap<>();

    static {
        PATHS.put(ISSUE, Pattern.compile("issues/ISSUE-\\d{2,5}\\.md"));
        PATHS.put(LOG, Pattern.compile("logs/[a-z0-9][a-z0-9-]*\\.log"));
        PATHS.put(DATA_CSV, Pattern.compile("data/[a-z0-9][a-z0-9-]*\\.csv"));
        PATHS.put(POLICY_DOC, Pattern.compile("docs/(?!meeting-)[a-z0-9][a-z0-9-]*\\.md"));
        PATHS.put(MEETING, Pattern.compile("docs/meeting-[a-z0-9-]+\\.md"));
        PATHS.put(CHANGELOG, Pattern.compile("CHANGELOG\\.md"));
    }

    static final List<String> KINDS = List.copyOf(PATHS.keySet());
    private static final Set<String> ROLES = Set.of(EVIDENCE, CONFUSING, BACKGROUND);

    /** 형태별 경로 예와 쓰는 법(영어 지시, 말투 예만 한국어) */
    private static final Map<String, String> GUIDE = Map.of(
            ISSUE, "issues/ISSUE-142.md — an issue thread: a title line \"# ISSUE-<the number in the file name>: …\" (code corrects the number), a line with 상태/담당/등록일, then comments from several named people, "
                    + "each \"**<name>** (MM-DD HH:MM): …\" (different people and times in every task). Comments about other topics are the noise.",
            LOG, "logs/2026-06-orders.log — an operations log: one event per line \"2026-06-12 14:03:11 INFO  [reward] …\" with a time and a level (INFO, WARN, ERROR). "
                    + "A fact sentence sits verbatim inside one line's message. Lines about other events are the noise.",
            DATA_CSV, "data/settlement-2026-06.csv — a data export: a header line of column names, then one row per record. A fact IS one row, written verbatim "
                    + "(values separated by commas, no spaces after commas); the header names the columns of those rows. Other rows are the noise. "
                    + "A value that itself contains a comma is wrapped in double quotes (\"a, b\"); never replace the comma with the middle dot (·) or a semicolon. "
                    + "Every row has the same layout: a column holds the same kind of value in every row (if one row names a record by an id, every row does), no space after a comma.",
            POLICY_DOC, "docs/support-policy.md — a policy or guide document: \"# title\", \"## \" sections and numbered clauses (1.1, 1.2). Clauses about other topics are the noise.",
            MEETING, "docs/meeting-0612.md — meeting minutes: a title with date and attendees, \"## 안건\", speaker remarks and 결정/남은 질문 items. Other agenda items are the noise.",
            CHANGELOG, "CHANGELOG.md — a change history: \"## v1.4.2 (2026-06-03)\" sections with bullet items (추가/수정/제거). Unrelated entries are the noise.");

    private ArtifactService() {}

    // ---- 형태 고르기 ----

    /** 테스트에서 형태 조합을 고정한다(null 이면 무작위). 운영 코드는 건드리지 않는다 */
    static volatile List<String> forcedKinds;

    /** 과제마다 2~3가지 형태를 무작위로 고른다(같은 조합만 되풀이하지 않게). 로그와 데이터만 있는 조합은 피한다(헷갈리는 자료를 쓰기 어렵다) */
    static List<String> pickKinds(Random random) {
        List<String> forced = forcedKinds;
        if (forced != null) return forced;
        List<String> all = new ArrayList<>(KINDS);
        Collections.shuffle(all, random);
        int n = 2 + random.nextInt(2);
        List<String> picked = new ArrayList<>(all.subList(0, n));
        if (picked.stream().allMatch(k -> k.equals(LOG) || k.equals(DATA_CSV))) picked.set(picked.size() - 1, ISSUE.equals(picked.getFirst()) ? MEETING : ISSUE);
        return List.copyOf(picked);
    }

    /**
     * 이 과제의 업무 자료 이름(코드가 정함): 형태별 파일 경로와 자료 안 날짜(월-일).
     * 모델이 늘 같은 이름(ISSUE-142, meeting-0612.md, 2026-06-orders.log)을 쓰면 필요한 자료를 이름으로 외울 수 있어서 과제마다 다르게 정한다
     */
    record Names(Map<String, String> paths, String monthDay, String judgmentStyle) {

        static final Names NONE = new Names(Map.of(), null, null);

        boolean any() {
            return !paths.isEmpty();
        }
    }

    private static final List<String> LOG_WORDS = List.of("orders", "access", "batch", "audit", "sync", "payments", "notify", "intake", "jobs");
    private static final List<String> DATA_WORDS = List.of("settlement", "ledger", "usage", "export", "intake", "roster", "ticket-stats", "daily-summary");
    private static final List<String> DOC_WORDS = List.of("support-policy", "ops-guide", "handling-rules", "billing-notes", "runbook", "service-guide", "faq-internal", "release-checklist");

    /** 형태마다 경로를 하나씩 정한다(같은 과제 안의 날짜는 같은 달·일). 형태의 경로 모양(PATHS)을 지킨다 */
    static Names pickNames(List<String> kinds, Random random) {
        if (forcedKinds != null) return Names.NONE; // 테스트가 형태를 고정하면 이름도 모델이 정한 대로 둔다
        int month = 3 + random.nextInt(9);
        int day = 1 + random.nextInt(27);
        String year = GenYearService.yearText();
        String mm = String.format("%02d", month);
        String md = mm + String.format("%02d", day);
        Map<String, String> paths = new LinkedHashMap<>();
        for (String k : kinds) {
            paths.put(k, switch (k) {
                case ISSUE -> "issues/ISSUE-" + (200 + random.nextInt(8800)) + ".md";
                case LOG -> "logs/" + year + "-" + mm + "-" + LOG_WORDS.get(random.nextInt(LOG_WORDS.size())) + ".log";
                case DATA_CSV -> "data/" + DATA_WORDS.get(random.nextInt(DATA_WORDS.size())) + "-" + year + "-" + mm + ".csv";
                case POLICY_DOC -> "docs/" + DOC_WORDS.get(random.nextInt(DOC_WORDS.size())) + ".md";
                case MEETING -> "docs/meeting-" + md + ".md";
                default -> "CHANGELOG.md";
            });
        }
        return new Names(Map.copyOf(paths), mm + "-" + String.format("%02d", day), JUDGMENT_STYLES.get(random.nextInt(JUDGMENT_STYLES.size())));
    }

    /** 판단 지점(열린 질문)을 자료에 놓는 방식. 과제마다 하나를 코드가 골라 "한 팀 요청, 다른 팀 반대, 다음 회의 안건" 3줄 틀이 되풀이되지 않게 한다 */
    static final List<String> JUDGMENT_STYLES = List.of(
            "one person asks a question in the thread and nobody answers it before the entries end (no agenda, no next meeting)",
            "a clause for a neighbouring situation that is silent about this case (the rule for this case is simply absent; no footnote saying that rules differ by case or are not settled)",
            "a policy change request: one entry asks the rule owner to change or define the handling of this case, quoting how it is handled today, with no decision recorded",
            "an operations incident report: the entry records one real case that hit this situation, what was done to close it, and that the written rules say nothing about it",
            "an audit finding: the entry notes that two records of this situation were treated differently and that no rule decides which is right, with no owner answer",
            "a handover memo from the previous owner: the entry lists what the owner did in this situation for two cases and says the choice was never written down",
            "two entries that were handled differently by two people on different days, each without comment on the other",
            "a partner's request that conflicts with the internal habit, mentioned in a single line without a decision");

    /** 코드가 고른 판단 지점 틀을 설계도 단계에도 알리는 줄(판단 지점의 질문과 선택지, 사실을 이 틀로 짠다) */
    static String judgmentFrameLine(String style) {
        if (style == null) return "";
        return "\nJudgment frame chosen by code: build this task's judgment point (question, options and their facts) in this frame: " + style
                + ". Never the frame \"two teams ask for different things, then a closing question\" unless the frame above says so.\n";
    }

    /** 이 경로의 형태(경로 모양이 맞는 첫 형태). 없으면 null */
    static String kindOf(String path) {
        if (path == null) return null;
        for (var e : PATHS.entrySet()) if (e.getValue().matcher(path).matches()) return e.getKey();
        return null;
    }

    // ---- 프롬프트 줄 ----

    /** 설계도 입력에 붙는 줄 */
    static String blueprintLine(List<String> kinds) {
        return blueprintLine(kinds, Names.NONE);
    }

    static String blueprintLine(List<String> kinds, Names names) {
        StringBuilder sb = new StringBuilder("\n업무 자료 형태(코드가 정함): ").append(String.join(", ", kinds)).append(".\n");
        if (names.any()) {
            sb.append("Artifact paths chosen by code: use exactly these paths for the first file of each kind (the example paths below only show the shape; never copy them): ")
                    .append(String.join(", ", kinds.stream().map(k -> names.paths().get(k)).toList())).append(". Entries inside the files are dated around ").append(names.monthDay()).append(".\n");
        }
        sb.append(judgmentFrameLine(names.judgmentStyle()));
        sb.append("Plan artifacts: ").append(MIN_ARTIFACTS).append("–").append(MAX_ARTIFACTS).append(" files using only these kinds (every kind at least once; a kind may repeat with another file name). "
                + "Each artifact is {path, kind, role} with a realistic path of its kind; paths are unique:\n");
        for (String k : kinds) sb.append("- ").append(k).append(": ").append(GUIDE.get(k)).append('\n');
        sb.append("role: EVIDENCE = holds facts that build the flaw or separate it from a wrong fix (at least ").append(MIN_EVIDENCE)
                .append(" such artifacts, each with at least one fact); CONFUSING = same business area (an old policy, a neighbouring rule, another feature's cases) but no fact that settles the flaw "
                        + "(at least 1); BACKGROUND = ordinary context. Facts of a CONFUSING or BACKGROUND artifact are plain noise facts, never evidence.\n")
                .append("facts.place = \"description\" or the path of an artifact. The flaw's evidence fact (flaws.evidence) and the basis fact of its separatedBy case sit in two DIFFERENT EVIDENCE artifacts, "
                        + "so no single file shows the rule: the candidate has to read both. Never write the flaw's wrong output in any artifact.\n")
                .append("neededFiles: the src files plus every EVIDENCE artifact path.");
        return sb.toString();
    }

    /** 작성 입력에 붙는 줄: 자료마다 경로, 형태, 역할과 그 형태의 틀 */
    static String writingLine(List<Artifact> artifacts) {
        return writingLine(artifacts, Names.NONE);
    }

    static String writingLine(List<Artifact> artifacts, Names names) {
        StringBuilder sb = new StringBuilder("\n업무 자료(코드가 정함):write one file per entry below into `artifacts` as {path, content} (content = the whole file text) "
                + "and leave `notes` as an empty string. Write each file in its own kind's voice and layout. Put every fact whose place is that path into that file verbatim "
                + "(a log fact verbatim inside one line, a CSV fact as one row), among ordinary entries of the same kind. A file without facts is an ordinary file of that kind about the same business area, "
                + "never stating the rule that settles the flaw. Every file is at least 600 Korean characters (a CSV: at least 12 rows).\n");
        if (names.monthDay() != null) {
            sb.append("Date the entries around ").append(names.monthDay()).append(" of ").append(GenYearService.yearText()).append(" (vary the clock times; the example dates and times below only show the layout, never copy them).\n");
            sb.append("Where an artifact holds a judgment fact, place the open point this way: ").append(names.judgmentStyle()).append(".\n");
        }
        for (Artifact a : artifacts) {
            sb.append("- ").append(a.path()).append(" (").append(a.kind()).append(", ").append(a.role()).append("): ").append(GUIDE.getOrDefault(a.kind(), "")).append('\n');
        }
        return sb.toString();
    }

    // ---- 설계도 검사 ----

    /**
     * 설계도의 업무 자료 검사: 개수, 경로와 형태, 고른 형태 사용, 역할(근거 2개 이상·헷갈리는 자료 1개 이상), 사실 자리, 근거 사실 나누기, 근거 자료의 사실.
     * kinds 는 코드가 고른 형태. 근거 나누기는 설계도 단계에서 실패로 걸고 부분 수정으로 고친다
     */
    static List<String> problems(DevOutputBlueprintDto o, BlueprintDto b, List<String> kinds, boolean e6) {
        return problems(o, b, kinds, Names.NONE, e6);
    }

    /** names: 코드가 정한 자료 이름. 형태마다 그 경로의 자료가 하나 있어야 한다(모델이 늘 같은 이름을 쓰지 못하게) */
    static List<String> problems(DevOutputBlueprintDto o, BlueprintDto b, List<String> kinds, Names names, boolean e6) {
        List<String> bad = new ArrayList<>();
        List<Artifact> list = o.artifactList();
        for (String k : kinds) {
            String want = names.paths().get(k);
            if (want != null && list.stream().noneMatch(a -> want.equals(a.path()))) bad.add("코드가 정한 업무 자료 경로 " + want + " (" + k + ")가 artifacts 에 없습니다. 그 경로를 그대로 쓰세요");
        }
        if (list.size() < MIN_ARTIFACTS || list.size() > MAX_ARTIFACTS) {
            bad.add("업무 자료(artifacts)는 " + MIN_ARTIFACTS + "~" + MAX_ARTIFACTS + "개여야 합니다(지금 " + list.size() + "개). 고른 형태: " + kinds);
        }
        Set<String> paths = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
        int evidence = 0, confusing = 0;
        for (Artifact a : list) {
            if (!paths.add(a.path())) bad.add("업무 자료 경로가 겹칩니다: " + a.path());
            if (a.kind() == null || !PATHS.containsKey(a.kind())) {
                bad.add("업무 자료 " + a.path() + " 의 형태(kind)가 " + KINDS + " 중 하나가 아닙니다: " + a.kind());
                continue;
            }
            used.add(a.kind());
            if (!kinds.contains(a.kind())) bad.add("업무 자료 " + a.path() + " 의 형태 " + a.kind() + " 는 코드가 고른 형태 " + kinds + " 에 없습니다");
            if (!PATHS.get(a.kind()).matcher(a.path()).matches()) bad.add("업무 자료 경로 " + a.path() + " 가 " + a.kind() + " 형태의 경로 모양이 아닙니다(예: " + example(a.kind()) + ")");
            if (a.role() == null || !ROLES.contains(a.role())) bad.add("업무 자료 " + a.path() + " 의 역할(role)이 EVIDENCE·CONFUSING·BACKGROUND 중 하나가 아닙니다: " + a.role());
            else if (EVIDENCE.equals(a.role())) evidence++;
            else if (CONFUSING.equals(a.role())) confusing++;
        }
        for (String k : kinds) if (!used.contains(k)) bad.add("코드가 고른 형태 " + k + " 의 업무 자료가 없습니다");
        if (evidence < MIN_EVIDENCE) bad.add("근거 자료(role=EVIDENCE)가 " + evidence + "개입니다. " + MIN_EVIDENCE + "개 이상이어야 결함 근거를 나눌 수 있습니다");
        if (confusing < 1) bad.add("헷갈리는 자료(role=CONFUSING)가 없습니다. 같은 영역이지만 근거가 없는 자료 1개 이상이 있어야 합니다");
        for (var f : nz(b.facts())) {
            if (f.place() != null && !BlueprintService.DESCRIPTION.equals(f.place()) && !paths.contains(f.place())) {
                bad.add("사실의 자리(place) " + f.place() + " 가 description 도, 업무 자료 경로도 아닙니다(\"notes\" 는 쓰지 않습니다)");
            }
        }
        for (Artifact a : list) {
            if (EVIDENCE.equals(a.role()) && nz(b.facts()).stream().noneMatch(f -> a.path().equals(f.place()))) {
                bad.add("근거 자료 " + a.path() + " 에 place 가 그 경로인 사실이 1개 이상 있어야 합니다");
            }
        }
        if (e6) {
            for (Artifact a : list) {
                if (EVIDENCE.equals(a.role()) && !nz(b.neededFiles()).contains(a.path())) bad.add("근거 자료 " + a.path() + " 가 neededFiles 에 없습니다");
            }
        }
        bad.addAll(trapFactProblems(b));
        return bad;
    }

    private static String example(String kind) {
        return switch (kind) {
            case ISSUE -> "issues/ISSUE-142.md";
            case LOG -> "logs/2026-06-orders.log";
            case DATA_CSV -> "data/settlement-2026-06.csv";
            case POLICY_DOC -> "docs/support-policy.md";
            case MEETING -> "docs/meeting-0612.md";
            default -> "CHANGELOG.md";
        };
    }

    /** 결함 근거 사실과 그 결함을 가르는 사례(separatedBy)의 근거 사실은 서로 다른 EVIDENCE 자료에 있어야 한다(M6, 비개발 BizBlueprintService.trapFactProblems 와 같은 원칙) */
    static List<String> trapFactProblems(BlueprintDto b) {
        List<String> bad = new ArrayList<>();
        Set<String> evidencePaths = evidencePaths(b);
        for (var f : nz(b.flaws())) {
            String evPlace = placeOf(b, f.evidence());
            if (evPlace == null || !evidencePaths.contains(evPlace)) {
                bad.add("결함 근거 사실(" + clip(f.evidence()) + ")이 근거 자료(role=EVIDENCE)에 있지 않습니다(place: " + evPlace + "). description 이 아니라 근거 자료 경로에 두세요");
                continue;
            }
            var sep = separating(b, f);
            if (sep == null || blank(sep.basis())) continue; // separatedBy 자체의 누락은 다른 검사가 말한다
            String sepPlace = placeOf(b, sep.basis());
            if (sepPlace == null || !evidencePaths.contains(sepPlace)) {
                bad.add("결함을 가르는 사례 " + sep.name() + " 의 근거 사실(" + clip(sep.basis()) + ")이 근거 자료(role=EVIDENCE)에 있지 않습니다(place: " + sepPlace + ")");
            } else if (sepPlace.equals(evPlace)) {
                bad.add("결함 근거 사실과 그 결함을 가르는 사례 " + sep.name() + " 의 근거 사실이 모두 " + evPlace + " 한 자료에 있습니다. 그 자료 하나만 붙여도 풀리니 서로 다른 근거 자료에 나눠 두세요"
                        + "(두 사실은 서로 다른 문장이어야 하고, 어느 한쪽만 읽어서는 규칙이 보이지 않아야 합니다)");
            }
        }
        return bad;
    }

    /**
     * 근거가 한 자료에 몰렸을 때 코드가 고친다(내용을 새로 쓰지 않고 자리만 옮긴다): 가르는 사례의 근거 사실을 다른 근거 자료로 옮긴다.
     * 고칠 게 없으면 같은 설계도를 돌려준다
     */
    static BlueprintDto spreadTrapFacts(BlueprintDto b) {
        if (trapFactProblems(b).isEmpty()) return b;
        List<String> evidence = new ArrayList<>(evidencePaths(b));
        List<BlueprintDto.Fact> facts = new ArrayList<>(nz(b.facts()));
        boolean changed = false;
        for (var f : nz(b.flaws())) {
            var sep = separating(b, f);
            if (sep == null || blank(sep.basis())) continue;
            String evPlace = placeOf(b, f.evidence());
            String sepPlace = placeOf(b, sep.basis());
            if (evPlace == null || !evPlace.equals(sepPlace)) continue;
            String target = evidence.stream().filter(p -> !p.equals(evPlace)).findFirst().orElse(null);
            if (target == null) continue;
            String norm = GenTextService.norm(sep.basis());
            for (int i = 0; i < facts.size(); i++) {
                if (GenTextService.norm(facts.get(i).text()).equals(norm)) {
                    facts.set(i, new BlueprintDto.Fact(facts.get(i).text(), target));
                    changed = true;
                }
            }
        }
        return changed ? b.withPlan(facts, b.docs(), b.neededFiles(), b.fillers()) : b;
    }

    private static BlueprintDto.Case separating(BlueprintDto b, BlueprintDto.Flaw f) {
        if (blank(f.separatedBy())) return null;
        String name = f.separatedBy().strip();
        return nz(b.cases()).stream().filter(c -> name.equals(c.name())).findFirst().orElse(null);
    }

    private static String placeOf(BlueprintDto b, String text) {
        if (blank(text)) return null;
        String norm = GenTextService.norm(text);
        return nz(b.facts()).stream().filter(f -> GenTextService.norm(f.text()).equals(norm)).map(BlueprintDto.Fact::place).findFirst().orElse(null);
    }

    /** 설계도 docs(경로, 역할)에서 근거 자료 경로들 */
    static Set<String> evidencePaths(BlueprintDto b) {
        Set<String> out = new LinkedHashSet<>();
        for (var d : nz(b.docs())) if (EVIDENCE.equals(d.role())) out.add(d.path());
        return out;
    }

    /** 흔한 첨부 풀이에서 하나씩 붙여 볼 근거 자료 경로(이름순, 최대 limit 개) */
    static List<String> evidencePathsSorted(BlueprintDto b, int limit) {
        return evidencePaths(b).stream().sorted().limit(limit).toList();
    }

    private static String clip(String s) {
        return s == null ? "" : s.length() > 50 ? s.substring(0, 50) + "…" : s;
    }

    // ---- 작성 결과 검사 ----

    private static final Pattern TIME = Pattern.compile("\\d{2}:\\d{2}");

    /**
     * 작성 결과 검사: 자료마다 글이 있고 그 형태의 틀(이슈 제목, 로그의 시각, CSV 칸, 소제목, 안건, 버전)을 갖추고,
     * 사실이 자기 자리 자료에 그대로 있고, 근거 사실이 근거 자료가 아닌 자료에 새지 않는다. 걸리면 작성 단계만 다시 한다
     */
    static GenCheckResultDto writtenCheck(DevOutputBlueprintDto o, BlueprintDto b, DevWritingDto w) {
        List<String> bad = new ArrayList<>();
        Map<String, String> content = new LinkedHashMap<>();
        for (var a : w.artifactList()) content.putIfAbsent(a.path(), a.content() == null ? "" : a.content());
        Set<String> trap = new LinkedHashSet<>();
        for (var f : nz(b.flaws())) {
            trap.add(f.evidence());
            var sep = separating(b, f);
            if (sep != null) trap.add(sep.basis());
        }
        for (Artifact a : o.artifactList()) {
            String text = content.get(a.path());
            if (text == null || text.strip().length() < 80) {
                bad.add(a.path() + ": 글이 없거나 너무 짧습니다");
                continue;
            }
            String form = formProblem(a.kind(), text);
            if (form != null) bad.add(a.path() + ": " + form);
            for (var f : nz(b.facts())) {
                if (a.path().equals(f.place()) && !GenTextService.containsLike(text, f.text())) bad.add(a.path() + ": 사실이 그대로 없음 — " + clip(f.text()));
            }
            if (!EVIDENCE.equals(a.role())) {
                for (String t : trap) if (!blank(t) && GenTextService.containsLike(text, t)) bad.add(a.path() + ": 근거 자료가 아닌데 결함 근거 문장이 들어 있음 — " + clip(t));
            }
        }
        if (bad.isEmpty()) return new GenCheckResultDto(WRITTEN_CHECK, true, "업무 자료 " + o.artifactList().size() + "개가 각 형태의 틀로 쓰였고 사실이 자기 자리에 그대로 있습니다.");
        return new GenCheckResultDto(WRITTEN_CHECK, false, String.join(" / ", bad.subList(0, Math.min(5, bad.size())))).withStages("WRITING");
    }

    /** 형태의 틀을 어기면 이유, 맞으면 null */
    static String formProblem(String kind, String text) {
        List<String> lines = text.lines().filter(l -> !l.isBlank()).toList();
        return switch (kind == null ? "" : kind) {
            case ISSUE -> lines.getFirst().startsWith("#") && lines.size() >= 4 ? null : "이슈는 \"# 제목\" 줄로 시작하고 댓글 줄이 이어져야 합니다";
            case LOG -> lines.stream().filter(l -> TIME.matcher(l).find()).count() * 10 >= lines.size() * 7L && lines.size() >= 5 ? null
                    : "로그는 줄마다 시각(HH:MM)과 수준이 있는 줄 5개 이상이어야 합니다";
            case DATA_CSV -> csvProblem(lines);
            case POLICY_DOC -> text.contains("## ") ? null : "정책 문서는 \"## \" 소제목이 있어야 합니다";
            case MEETING -> text.contains("안건") ? null : "회의록은 안건이 있어야 합니다";
            case CHANGELOG -> text.contains("## ") && Pattern.compile("v?\\d+\\.\\d+").matcher(text).find() ? null : "변경 이력은 \"## v1.4.2 (날짜)\" 꼴의 버전 소제목이 있어야 합니다";
            default -> null;
        };
    }

    private static String csvProblem(List<String> lines) {
        if (lines.size() < 5 || !lines.getFirst().contains(",")) return "데이터는 칸 이름 줄과 행 4개 이상이어야 합니다";
        int cols = csvCells(lines.getFirst()).size();
        long off = lines.stream().skip(1).filter(l -> csvCells(l).size() != cols).count();
        return off == 0 ? null : "행 " + off + "개의 칸 수가 칸 이름 줄과 다릅니다";
    }

    /** CSV 한 줄의 칸들(큰따옴표로 감싼 칸 안의 쉼표는 칸을 가르지 않고, "" 는 따옴표 한 글자). 칸 값은 따옴표를 벗긴 그대로 */
    static List<String> csvCells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else if (c == '"') quoted = false;
                else cur.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') {
                cells.add(cur.toString());
                cur.setLength(0);
            } else cur.append(c);
        }
        cells.add(cur.toString());
        return cells;
    }

    /** 칸 하나를 CSV 로 쓴다: 쉼표·큰따옴표·줄바꿈이 있으면 큰따옴표로 감싸고 안의 큰따옴표는 두 번 쓴다 */
    private static String csvCell(String cell) {
        return cell.contains(",") || cell.contains("\"") || cell.contains("\n") ? "\"" + cell.replace("\"", "\"\"") + "\"" : cell;
    }

    /**
     * CSV 자료 말끔히 하기(18차 검토 8번): 칸마다 앞뒤 공백을 떼고, 칸 안의 가운데점(·)은 쉼표로 바꾼 뒤 그 칸을 따옴표로 감싼다(칸 수는 그대로).
     * 쉼표를 가운데점으로 바꿔 쓴 칸이 응시 화면에 · 로 남지 않게 한다. 모델이 쓴 큰따옴표 칸은 그대로 읽어 같은 규칙으로 다시 쓴다
     */
    static String tidyCsv(String content) {
        if (content == null) return null;
        StringBuilder sb = new StringBuilder();
        for (String line : content.replace("\r\n", "\n").split("\n", -1)) {
            if (sb.length() > 0) sb.append('\n');
            if (line.isBlank()) {
                sb.append(line);
                continue;
            }
            sb.append(csvCells(line).stream().map(c -> csvCell(c.replaceAll("\\s*·\\s*", ", ").strip())).collect(java.util.stream.Collectors.joining(",")));
        }
        return sb.toString();
    }

    /** 설계도 artifacts 의 경로 목록(작성 결과를 이 경로로만 거른다) */
    static List<String> pathsOf(DevOutputBlueprintDto o) {
        return o.artifactList().stream().map(Artifact::path).toList();
    }

    /** 작성 결과에서 설계도 경로에 있는 자료만, 같은 경로는 앞의 것만 남긴다 */
    static List<DevWritingDto.Artifact> sanitized(DevOutputBlueprintDto o, DevWritingDto w) {
        List<String> allowed = pathsOf(o);
        Map<String, DevWritingDto.Artifact> out = new LinkedHashMap<>();
        for (var a : w.artifactList()) {
            if (a.content() != null && !a.content().isBlank() && allowed.contains(a.path())) out.putIfAbsent(a.path(), new DevWritingDto.Artifact(a.path(), a.path().endsWith(".csv") ? tidyCsv(a.content()) : withIssueTitle(a.path(), a.content())));
        }
        return List.copyOf(out.values());
    }

    private static final Pattern ISSUE_FILE = Pattern.compile("issues/ISSUE-(\\d+)\\.md");
    private static final Pattern ISSUE_TITLE = Pattern.compile("^(?<head>\\s*#\\s*ISSUE-)\\d+");

    /** 이슈 파일의 제목 줄 번호를 파일 이름의 번호로 맞춘다(모델이 프롬프트 예시의 ISSUE-142 를 그대로 쓰는 것을 막는다). 다른 글자는 건드리지 않는다 */
    static String withIssueTitle(String path, String content) {
        var file = ISSUE_FILE.matcher(path == null ? "" : path);
        if (!file.matches()) return content;
        return ISSUE_TITLE.matcher(content).replaceFirst("${head}" + file.group(1));
    }
}
