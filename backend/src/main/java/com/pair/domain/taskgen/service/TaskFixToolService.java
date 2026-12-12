package com.pair.domain.taskgen.service;

import static com.pair.domain.agent.service.AgentTextService.DEFAULT_LIMIT;
import static com.pair.domain.agent.service.AgentTextService.clip;
import static com.pair.domain.agent.service.AgentTextService.opt;
import static com.pair.domain.agent.service.AgentTextService.optInt;
import static com.pair.domain.agent.service.AgentTextService.req;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.agent.service.AgentTextService;
import com.pair.domain.agent.service.CalcToolService;
import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto.Change;
import com.pair.domain.taskgen.dto.TaskFixResultDto.FindingResult;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 과제 수정 에이전트의 도구 묶음 task-fix(설계 AI_에이전트_도구 4절). 과제 사본 하나(메모리)를 읽고 고치는 도구들을 만든다. 실행마다 새로 만들고, 원본과 DB 는 건드리지 않는다.
 * 워크플로 부품(TaskFixCheckService, TaskFixGuardService, TaskFixRewriteService, DocShapeFixService, BizDocDateGuardService)을 그대로 쓰므로 그것들이 패키지 안 전용인 taskgen/service 에 둔다.
 * <ul>
 * <li>읽기: list_docs, read_doc, search, read_findings, calc</li>
 * <li>고치기: edit_text, add_heading, rewrite_section, fix_dates, set_question_sources. 모두 사본에만 적용하고, 숫자가 바뀌거나 머리 정보, 소제목이 없어지거나 라벨이 남으면 거절한다</li>
 * <li>확인: run_checks(과제 전체 검사), show_changes. 끝내기 submit_fix 는 러너의 판정 도구이고, {@link #gate} 가 "공개 후보"인데 마지막 검사가 실패이면 거절한다</li>
 * </ul>
 * 되돌리기 도구는 없다. 실패하면 원본은 그대로다
 */
public final class TaskFixToolService {

    /** 실행 때 넘기는 도구 묶음 이름(정의의 toolsets) */
    public static final List<String> TOOLSETS = List.of("task-fix", "calc");
    public static final String SUBMIT = "submit_fix";

    private static final Pattern NUMBERED_HEADING = Pattern.compile("^(\\s*##\\s+)(\\d+)(\\.\\s+.*)$");
    private static final Pattern ANY_HEADING = Pattern.compile("^\\s*(#{1,6})\\s+(.*)$");
    private static final Pattern PROTECTED_PATH = Pattern.compile("(?i)(^|/)(src|tests?|cases)/|\\.(csv|java|py|cpp|json|in|out)$|answer");
    private static final int CONTEXT_CHARS = 400;

    private final TaskFixTaskDto original;
    private final List<TaskFixFindingDto> findings;
    private final TaskFixCheckService checks;
    private final TaskFixRewriteService rewriter;
    private final int maxRewrites;
    private final double rewriteCostCap;

    private final List<TaskFixDocDto> docs;
    private Map<String, List<String>> sources;
    private List<GenCheckResultDto> lastChecks;
    private boolean fresh;
    private int rewrites;
    private double rewriteCost;
    private final Set<String> dateFixed = new LinkedHashSet<>();
    /** fix_shape 로 표 줄, 긴 문단, 목록 길이를 코드가 줄인 글(줄인 줄의 숫자는 없어지므로 숫자 대조에서 뺀다) */
    private final Set<String> shapeFixed = new LinkedHashSet<>();

    /** 비어 있지 않으면 이 이름의 검사만 막는 실패로 본다(마무리 수정) */
    private final Set<String> focus;

    public TaskFixToolService(TaskFixTaskDto original, List<TaskFixFindingDto> findings, TaskFixCheckService checks, TaskFixRewriteService rewriter,
            int maxRewrites, double rewriteCostCap) {
        this(original, findings, checks, rewriter, maxRewrites, rewriteCostCap, Set.of());
    }

    public TaskFixToolService(TaskFixTaskDto original, List<TaskFixFindingDto> findings, TaskFixCheckService checks, TaskFixRewriteService rewriter,
            int maxRewrites, double rewriteCostCap, Set<String> focus) {
        this.focus = focus;
        this.original = original;
        this.findings = findings;
        this.checks = checks;
        this.rewriter = rewriter;
        this.maxRewrites = maxRewrites;
        this.rewriteCostCap = rewriteCostCap;
        this.docs = new ArrayList<>(original.docs());
        this.sources = original.questionSources();
    }

    public int rewrites() {
        return rewrites;
    }

    public double rewriteCost() {
        return rewriteCost;
    }

    public TaskFixTaskDto task() {
        return original.withDocs(docs).withSources(sources);
    }

    public List<AgentToolDto> tools() {
        return java.util.Arrays.asList(
                tool("list_docs", "List the editable texts of the task copy: documents (path, languages, kind, pages, lines), 'description', 'requirements' and 'question:N' texts, the question source marks and the file paths a question may cite.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}", a -> listDocs()),
                tool("read_doc", "Read one text with line numbers (fromLine and toLine limit it). 'file' is a path from list_docs, 'description', 'requirements' or 'question:N'. Multi-page documents show a '--- N쪽 ---' line before each later page. For a developer task with language versions, 'language' picks one (default: the first).",
                        "{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\"},\"language\":{\"type\":\"string\"},\"fromLine\":{\"type\":\"integer\",\"minimum\":1},\"toLine\":{\"type\":\"integer\",\"minimum\":1}},\"required\":[\"file\"],\"additionalProperties\":false}",
                        this::readDoc),
                tool("search", "Find a word or phrase in every text of the task copy (case and spaces ignored). Returns path[language]:line| text for up to 40 matches. Use it to find every place that mentions the same name, number or date.",
                        "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"],\"additionalProperties\":false}", this::search),
                tool("read_findings", "Read the reviewer's findings you were asked to fix (number, kind, target, description). Kinds ANSWER_KEY, HIDDEN_CASE, ANSWER_CODE, CSV_NUMBER, TRAP_DESIGN, NEW_FACTS cannot be fixed with these tools.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}", a -> readFindings()),
                CalcToolService.tool(Map.of()),
                writeTool("edit_text","Replace one exact piece of text with another in a document, the description, the requirements or a question. 'find' must occur exactly once in the text (add surrounding words to make it unique), including punctuation. A developer task's language versions are all edited together (pass 'language' to edit one only). Refused when a number, date, the head-information lines or a heading would change, or the answer key, hidden cases, answer code or CSV numbers are the target. Use fix_dates for date problems.",
                        "{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\"},\"find\":{\"type\":\"string\"},\"replace\":{\"type\":\"string\"},\"language\":{\"type\":\"string\"}},\"required\":[\"file\",\"find\",\"replace\"],\"additionalProperties\":false}",
                        this::editText),
                writeTool("add_heading","Insert a new section (heading + body) into a document before line 'beforeLine' of read_doc's numbering. The code writes the heading in the document's own shape ('## N. title', and renumbers the later headings). 'heading' is the title text only (no # and no number). 'body' must be written only from facts already in the document: a number that is not in the document is refused. Needs at least one sentence of body.",
                        "{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\"},\"beforeLine\":{\"type\":\"integer\",\"minimum\":1},\"heading\":{\"type\":\"string\"},\"body\":{\"type\":\"string\"},\"language\":{\"type\":\"string\"}},\"required\":[\"file\",\"beforeLine\",\"heading\",\"body\"],\"additionalProperties\":false}",
                        this::addHeading),
                writeTool("rewrite_section","Have a model rewrite ONE section (from its heading to the next heading; pass heading 'ALL' for the whole body, and always 'ALL' for description, requirements and questions) following your instruction. The head-information lines are not shown to the model and are put back by the code. Refused when numbers or headings change or a template label leaks. Costs money and is limited: use edit_text for small changes.",
                        "{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\"},\"heading\":{\"type\":\"string\"},\"instruction\":{\"type\":\"string\"},\"language\":{\"type\":\"string\"}},\"required\":[\"file\",\"heading\",\"instruction\"],\"additionalProperties\":false}",
                        this::rewriteSection),
                writeTool("fix_dates","Run the generator's date repair on one document: the written-date and deadlines are moved so they agree with the document kind's window. This changes dates, so it is allowed only for a document that a DATE finding names; any other document keeps its dates.",
                        "{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\"}},\"required\":[\"file\"],\"additionalProperties\":false}", this::fixDates),
                writeTool("fix_shape","Run the generator's size repair on one document: too many table rows are cut (rows holding protected facts stay), over-long paragraphs are split, over-long lists are merged, empty headings are removed. Rows that are cut lose their numbers, so use it only when run_checks reports a size problem (분량) for this document, and read the result with show_changes.",
                        "{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\"}},\"required\":[\"file\"],\"additionalProperties\":false}", this::fixShape),
                writeTool("set_question_sources","Set which task files a question cites as its sources (at least 2 different files). Files that are not in the task are refused; list_docs shows the allowed paths.",
                        "{\"type\":\"object\",\"properties\":{\"question\":{\"type\":\"string\"},\"files\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"question\",\"files\"],\"additionalProperties\":false}",
                        this::setSources),
                writeTool("run_checks","Run the generator's automatic checks (dates, shape, size, format, requirements format, source marks) on the WHOLE task copy, including documents you did not touch. Shows each check with pass or fail. Call it after your edits and before submit_fix.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}", a -> runChecks()),
                tool("show_changes", "Show what differs from the original so far: removed lines ('- ') and added lines ('+ ') per text, and changed source marks.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}", a -> showChanges()));
    }

    private static AgentToolDto tool(String name, String description, String schema, java.util.function.Function<JsonNode, String> handler) {
        return new AgentToolDto(name, description, schema, handler);
    }

    /** 문서, 출처, 재작성 횟수, 검사 결과를 고치는 도구. 같은 턴에 있으면 순서대로 돈다 */
    private static AgentToolDto writeTool(String name, String description, String schema, java.util.function.Function<JsonNode, String> handler) {
        return AgentToolDto.serial(name, description, schema, handler);
    }

    // ---- 읽기 ----

    private String listDocs() {
        StringBuilder sb = new StringBuilder();
        Map<String, List<TaskFixDocDto>> byPath = new LinkedHashMap<>();
        for (var d : docs) byPath.computeIfAbsent(d.path(), k -> new ArrayList<>()).add(d);
        for (var e : byPath.entrySet()) {
            List<TaskFixDocDto> v = e.getValue();
            TaskFixDocDto first = v.getFirst();
            sb.append(e.getKey());
            if (!first.language().isEmpty()) {
                sb.append(" [").append(String.join(", ", v.stream().map(TaskFixDocDto::language).toList())).append(']');
                if (v.stream().anyMatch(d -> !d.pages().equals(first.pages()))) sb.append(" (language versions differ)");
            }
            if (first.kind() != null) sb.append(" kind=").append(first.kind());
            sb.append(" pages=").append(first.pages().size()).append(" lines=").append(flat(first.pages()).size()).append('\n');
        }
        sb.append("\nQuestion source marks: ").append(sources.isEmpty() ? "(none)" : sources.toString());
        sb.append("\nTask file paths a question may cite: ").append(original.filePaths().isEmpty() ? "(any)" : String.join(", ", original.filePaths()));
        return sb.toString();
    }

    private String readDoc(JsonNode a) {
        TaskFixDocDto d = variants(req(a, "file"), opt(a, "language")).getFirst();
        return AgentTextService.numberedLines(String.join("\n", flat(d.pages())), optInt(a, "fromLine"), optInt(a, "toLine"), DEFAULT_LIMIT * 2);
    }

    private String search(JsonNode a) {
        String needle = squash(req(a, "query"));
        StringBuilder sb = new StringBuilder();
        int found = 0;
        List<String> seen = new ArrayList<>();
        for (var d : docs) {
            String sig = d.path() + "|" + d.pages().hashCode();
            if (seen.contains(sig)) continue;
            seen.add(sig);
            List<String> lines = flat(d.pages());
            for (int i = 0; i < lines.size(); i++) {
                if (!squash(lines.get(i)).contains(needle)) continue;
                if (++found <= 40) sb.append(d.path()).append(d.language().isEmpty() ? "" : "[" + d.language() + "]").append(':').append(i + 1).append("| ").append(clip(lines.get(i).strip(), 300)).append('\n');
            }
        }
        if (found == 0) return "(no matches)";
        if (found > 40) sb.append("... ").append(found - 40).append(" more matches; narrow the query\n");
        return sb.toString().stripTrailing();
    }

    private String readFindings() {
        if (findings.isEmpty()) return "(no findings)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < findings.size(); i++) {
            TaskFixFindingDto f = findings.get(i);
            sb.append(i + 1).append(". ").append(f.kind()).append(f.kind().way() == FixKindDto.Way.NONE ? " (cannot be fixed with these tools)" : "");
            if (!f.file().isBlank()) sb.append(" target=").append(f.file());
            if (!f.description().isBlank()) sb.append(" | ").append(f.description());
            if (!f.args().isEmpty()) sb.append(" | args=").append(f.args());
            sb.append('\n');
        }
        return sb.toString().stripTrailing();
    }

    // ---- 고치기 ----

    private String editText(JsonNode a) {
        String file = req(a, "file");
        String find = a.path("find").asText("");
        String replace = a.path("replace").asText("");
        if (find.isEmpty()) throw new AgentToolException("find must not be empty");
        if (find.equals(replace)) throw new AgentToolException("replace is the same as find");
        String language = opt(a, "language");
        List<TaskFixDocDto> targets = variants(file, language);
        refuseProtected(targets.getFirst());
        Map<String, List<String>> next = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (var d : targets) {
            int total = 0, at = -1;
            for (int i = 0; i < d.pages().size(); i++) {
                int c = count(d.pages().get(i), find);
                total += c;
                if (c > 0) at = i;
            }
            if (total == 0) {
                missing.add(label(d));
                continue;
            }
            if (total > 1) throw new AgentToolException("'find' occurs " + total + " times in " + label(d) + "; add surrounding words so it is exactly one place");
            List<String> pages = new ArrayList<>(d.pages());
            pages.set(at, pages.get(at).replace(find, replace));
            check(d, pages);
            next.put(d.key(), pages);
        }
        if (next.isEmpty()) throw new AgentToolException("'find' was not found in " + file + ". It must match the text exactly, including spaces and punctuation; use read_doc or search");
        if (!missing.isEmpty()) throw new AgentToolException("'find' was found in some language versions but not in " + missing + ". Pass 'language' to edit one version, or make the text match all");
        apply(next);
        return "OK: 1 place replaced in " + names(targets) + ". New text: " + clip(around(next.get(targets.getFirst().key()), replace), CONTEXT_CHARS);
    }

    private String addHeading(JsonNode a) {
        String file = req(a, "file");
        int line = a.path("beforeLine").asInt();
        String title = req(a, "heading").replaceFirst("^\\s*#+\\s*", "").replaceFirst("^\\d+[.)]\\s*", "").strip();
        String body = req(a, "body").strip();
        if (title.isEmpty() || title.length() > 40 || title.contains("\n")) throw new AgentToolException("heading must be a short one-line title (at most 40 characters)");
        TaskFixDocDto doc = variants(file, opt(a, "language")).getFirst();
        if (doc.pseudo()) throw new AgentToolException("Headings can only be added to documents, not to description, requirements or questions");
        refuseProtected(doc);
        List<String> unknown = unknownWords(title + " " + body);
        if (!unknown.isEmpty()) throw new AgentToolException("Refused: the new section uses words that appear nowhere in the task's texts (" + unknown + "). Write it only from facts already stated in this document or the other documents, in their words");
        for (String p : doc.pages()) {
            for (String h : PdfMarkdownService.headings(p)) if (normalize(h).equals(normalize(title))) throw new AgentToolException("A heading '" + title + "' already exists in " + doc.path());
        }
        List<List<String>> pages = new ArrayList<>();
        for (String p : doc.pages()) pages.add(new ArrayList<>(lines(p)));
        int[] at = locate(doc.pages(), line);
        if (at[0] == 0) at[1] = Math.max(at[1], PdfMarkdownService.metaLines(doc.pages().getFirst()));
        boolean numbered = pages.stream().flatMap(List::stream).anyMatch(l -> NUMBERED_HEADING.matcher(l).matches());
        List<String> block = new ArrayList<>();
        List<String> target = pages.get(at[0]);
        int idx = Math.min(at[1], target.size());
        if (idx > 0 && !target.get(idx - 1).isBlank()) block.add("");
        block.add(numbered ? "## 0. " + title : "## " + title);
        block.add("");
        block.addAll(lines(body));
        if (idx < target.size() && !target.get(idx).isBlank()) block.add("");
        target.addAll(idx, block);
        if (numbered) renumber(pages);
        List<String> after = pages.stream().map(l -> String.join("\n", l)).toList();
        check(doc, withoutHeadingNumbers(after), withoutHeadingNumbers(doc.pages()));
        List<TaskFixDocDto> same = docs.stream().filter(d -> d.path().equals(doc.path()) && d.pages().equals(doc.pages())).toList();
        Map<String, List<String>> next = new LinkedHashMap<>();
        same.forEach(d -> next.put(d.key(), after));
        apply(next);
        return "OK: section added in " + names(same) + ". Now: " + clip(around(after, title), CONTEXT_CHARS);
    }

    private static final Pattern WORD = Pattern.compile("[가-힣]{2,}|[A-Za-z]{3,}");
    /** 새 소제목 글에 써도 되는 연결 낱말(사실이 아님) */
    private static final Set<String> FUNCTION_WORDS = Set.of("아래", "위의", "다음", "같음", "같이", "정리", "정리함", "내용", "사항", "항목", "확인", "확인함", "구분", "기준", "기준으로", "대조함", "대조", "표와", "표는", "있음", "없음");

    /** 새 글의 낱말 가운데 과제의 모든 글에 없는 것(낱말 끝의 조사 1~2자는 떼고 본다). 하나라도 있으면 새 사실을 지어냈을 수 있다 */
    private List<String> unknownWords(String text) {
        StringBuilder corpus = new StringBuilder();
        for (var d : original.docs()) d.pages().forEach(p -> corpus.append(p).append('\n'));
        String all = corpus.toString();
        List<String> unknown = new ArrayList<>();
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            String w = m.group();
            if (FUNCTION_WORDS.contains(w) || all.contains(w)) continue;
            boolean known = false;
            for (int cut = 1; cut <= 2 && w.length() - cut >= 2 && !known; cut++) known = all.contains(w.substring(0, w.length() - cut));
            if (!known && !unknown.contains(w)) unknown.add(w);
        }
        return unknown;
    }

    private static void renumber(List<List<String>> pages) {
        int n = 0;
        for (List<String> p : pages) {
            for (int i = 0; i < p.size(); i++) {
                Matcher m = NUMBERED_HEADING.matcher(p.get(i));
                if (m.matches()) p.set(i, m.group(1) + (++n) + m.group(3));
            }
        }
    }

    private String rewriteSection(JsonNode a) {
        String file = req(a, "file");
        String heading = req(a, "heading");
        String instruction = req(a, "instruction");
        TaskFixDocDto doc = variants(file, opt(a, "language")).getFirst();
        refuseProtected(doc);
        if (rewrites >= maxRewrites) throw new AgentToolException("Rewrite budget used up (" + maxRewrites + " rewrites). Use edit_text, or finish with what you have");
        if (rewriteCost >= rewriteCostCap) throw new AgentToolException("Rewrite cost budget used up. Use edit_text, or finish with what you have");
        TaskFixGuardService.Split split = TaskFixGuardService.split(doc.pages());
        String bodyText = String.join("\n" + TaskFixRewriteService.PAGE_MARK + "\n", split.body());
        List<String> all = lines(bodyText);
        int from = 0, to = all.size();
        if (!doc.pseudo() && !"ALL".equalsIgnoreCase(heading.strip())) {
            from = -1;
            int level = 0;
            for (int i = 0; i < all.size(); i++) {
                Matcher m = ANY_HEADING.matcher(all.get(i));
                if (!m.matches()) continue;
                if (from < 0 && normalize(m.group(2)).contains(normalize(heading))) {
                    from = i;
                    level = m.group(1).length();
                } else if (from >= 0 && m.group(1).length() <= level) {
                    to = i;
                    break;
                }
            }
            if (from < 0) throw new AgentToolException("No heading matching '" + heading + "' in " + doc.path() + ". Headings: " + headingsOf(doc));
        }
        String section = String.join("\n", all.subList(from, to)).strip();
        TaskFixRewriteService.Rewritten r = rewriter.rewrite(instruction, section);
        rewrites++;
        rewriteCost += r.costUsd();
        if (Thread.currentThread().isInterrupted()) throw new AgentToolException("The rewrite was cancelled (timed out) and was not applied");
        if (r.text() == null || r.text().isBlank()) throw new AgentToolException("The rewrite came back empty and was rejected");
        List<String> rebuilt = new ArrayList<>(all.subList(0, from));
        rebuilt.addAll(lines(r.text().strip()));
        if (to < all.size()) {
            rebuilt.add("");
            rebuilt.addAll(all.subList(to, all.size()));
        }
        List<String> pages = TaskFixGuardService.attach(split.head(), TaskFixWorkflowService.splitPages(String.join("\n", rebuilt)));
        if (pages.isEmpty()) throw new AgentToolException("The rewrite came back empty and was rejected");
        pages = finished(doc, pages);
        check(doc, pages);
        List<String> done = pages;
        List<TaskFixDocDto> same = docs.stream().filter(d -> d.path().equals(doc.path()) && d.pages().equals(doc.pages())).toList();
        Map<String, List<String>> next = new LinkedHashMap<>();
        same.forEach(d -> next.put(d.key(), done));
        apply(next);
        return "OK: section rewritten in " + names(same) + " (rewrite " + rewrites + " of " + maxRewrites + "). Changed lines:\n" + clip(String.join("\n", TaskFixWorkflowService.diff(String.join("\n\n", doc.pages()), String.join("\n\n", done))), 2000);
    }

    /** 다시 쓴 뒤 워크플로와 같은 코드 수선(분량, 표 줄, 요구사항 번호) */
    private List<String> finished(TaskFixDocDto d, List<String> pages) {
        if (d.pseudo()) return d.requirements() ? TaskFixCheckService.fixedRequirements(pages) : pages;
        return DocShapeFixService.fixed(d.kind(), pages, original.protectedTexts());
    }

    private String fixDates(JsonNode a) {
        List<TaskFixDocDto> targets = variants(req(a, "file"), null);
        TaskFixDocDto first = targets.getFirst();
        if (!dateFindingFor(first)) throw new AgentToolException("fix_dates is only for a document that a DATE finding names (" + first.path() + " is not named by one). Its dates must stay as they are; if run_checks fails because of its dates, report that as unfixed");
        if (first.pseudo() || first.kind() == null) throw new AgentToolException(first.path() + " has no document kind, so its dates cannot be repaired by code. Use edit_text only if a finding asks for a specific date change");
        Map<String, List<String>> next = new LinkedHashMap<>();
        for (var d : targets) {
            List<String> fixed = BizDocDateGuardService.alignedPages(d.kind(), d.pages());
            if (!fixed.equals(d.pages())) next.put(d.key(), fixed);
        }
        if (next.isEmpty()) return "No change: the date repair found nothing to move. Remaining date problems: " + BizDocDateGuardService.problems(first.pages(), null);
        apply(next);
        dateFixed.addAll(next.keySet());
        return "OK: dates repaired in " + names(targets) + ". Changed lines:\n" + clip(String.join("\n", TaskFixWorkflowService.diff(String.join("\n\n", first.pages()), String.join("\n\n", next.get(first.key())))), 1500);
    }

    private String fixShape(JsonNode a) {
        List<TaskFixDocDto> targets = variants(req(a, "file"), null);
        TaskFixDocDto first = targets.getFirst();
        if (first.pseudo()) throw new AgentToolException("fix_shape works on documents, not on description, requirements or questions");
        refuseProtected(first);
        Map<String, List<String>> next = new LinkedHashMap<>();
        for (var d : targets) {
            List<String> fixed = DocShapeFixService.fixed(d.kind(), d.pages(), original.protectedTexts());
            String problem = TaskFixGuardService.problem(d.pages(), fixed);
            if (problem != null) throw new AgentToolException("Refused: " + problem);
            if (!dates(d.pages()).equals(dates(fixed))) throw new AgentToolException("Refused: the size repair would change dates in " + d.path() + ", and dates must stay as they are");
            if (!fixed.equals(d.pages())) next.put(d.key(), fixed);
        }
        if (next.isEmpty()) return "No change: nothing in " + first.path() + " needed the size repair (or the protected facts keep the rows)";
        apply(next);
        shapeFixed.addAll(next.keySet());
        return "OK: size repair done in " + names(targets) + ". Changed lines:\n" + clip(String.join("\n", TaskFixWorkflowService.diff(String.join("\n\n", first.pages()), String.join("\n\n", next.get(first.key())))), 1500);
    }

    private String setSources(JsonNode a) {
        String q = req(a, "question").strip().replaceFirst("^question:", "");
        if (!sources.containsKey(q)) throw new AgentToolException("No question '" + q + "'. Questions with source marks: " + sources.keySet());
        List<String> files = new ArrayList<>();
        a.path("files").forEach(f -> files.add(f.asText().strip()));
        List<String> unknown = files.stream().filter(f -> !original.filePaths().isEmpty() && !original.filePaths().contains(f)).toList();
        if (!unknown.isEmpty()) throw new AgentToolException("These files are not in the task: " + unknown + ". Allowed paths: " + String.join(", ", original.filePaths()));
        Map<String, List<String>> next = new LinkedHashMap<>(sources);
        next.put(q, files);
        sources = next;
        fresh = false;
        List<String> left = TaskFixCheckService.sourceProblems(task()).stream().filter(p -> p.startsWith("문항 " + q + "의")).toList();
        return left.isEmpty() ? "OK: question " + q + " now cites " + files : "Saved " + files + " but a problem remains: " + String.join(" / ", left);
    }

    // ---- 확인 ----

    /**
     * focus 가 있으면 그 검사(와 이름 뒤에 " (관련 적은 문서)" 같은 꼬리표가 붙은 판)만 막는 실패로 두고 나머지는 경고로 낮춘다.
     * 마무리 수정은 허용 목록 밖의 검사가 생성 때 이미 통과한 과제만 받으므로, 밖의 실패는 글을 바꿔서 생긴 게 아니면 에이전트 책임이 아니다
     */
    static List<GenCheckResultDto> scoped(Set<String> focus, List<GenCheckResultDto> list) {
        if (focus == null || focus.isEmpty()) return list;
        List<GenCheckResultDto> out = new ArrayList<>();
        for (GenCheckResultDto c : list) {
            boolean mine = focus.stream().anyMatch(f -> c.name().equals(f) || c.name().startsWith(f + " ("));
            out.add(mine || c.ok() ? c : new GenCheckResultDto(c.name(), false, c.detail(), GenCheckResultDto.WARN, c.stages()));
        }
        return out;
    }

    private String runChecks() {
        lastChecks = scoped(focus, checks.run(task(), Set.of()));
        fresh = true;
        return summary(lastChecks);
    }

    static String summary(List<GenCheckResultDto> list) {
        StringBuilder sb = new StringBuilder();
        long blocking = list.stream().filter(GenCheckResultDto::needsRegeneration).count();
        for (var c : list) sb.append(c.ok() ? "[OK] " : c.needsRegeneration() ? "[FAIL] " : "[WARN] ").append(c.name()).append(": ").append(c.detail()).append('\n');
        sb.append(blocking == 0 ? "All blocking checks pass." : blocking + " blocking check(s) fail.");
        return sb.toString();
    }

    private String showChanges() {
        StringBuilder sb = new StringBuilder();
        Map<String, TaskFixDocDto> was = new HashMap<>();
        original.docs().forEach(d -> was.put(d.key(), d));
        for (var d : docs) {
            TaskFixDocDto o = was.get(d.key());
            if (o == null || o.pages().equals(d.pages())) continue;
            sb.append("== ").append(label(d)).append(" ==\n");
            sb.append(String.join("\n", TaskFixWorkflowService.diff(String.join("\n\n", o.pages()), String.join("\n\n", d.pages())))).append('\n');
        }
        if (!sources.equals(original.questionSources())) sb.append("== question sources ==\nbefore: ").append(original.questionSources()).append("\nnow: ").append(sources).append('\n');
        return sb.isEmpty() ? "(no changes yet)" : clip(sb.toString().stripTrailing(), DEFAULT_LIMIT * 2);
    }

    // ---- 끝내기 ----

    /** 판정 제출 검문: "고쳐서 공개 후보"인데 마지막 run_checks 이후 글이 바뀌었거나 검사가 실패이거나 못 고치는 지적이 있으면 거절 글. 통과면 null */
    public String gate(JsonNode verdict) {
        if (!TaskFixResultDto.PUBLISH.equals(verdict.path("verdict").asText())) return null;
        List<String> none = findings.stream().filter(f -> f.kind().way() == FixKindDto.Way.NONE).map(f -> f.kind().name()).distinct().toList();
        if (!none.isEmpty()) return "Findings that cannot be fixed with these tools exist (" + none + "), so the verdict must be 공개 안 함.";
        if (lastChecks == null) return "run_checks has never been called. Call it, fix what fails, and submit again.";
        if (!fresh) return "The texts changed after the last run_checks. Call run_checks again before submitting a publish verdict.";
        List<String> failing = lastChecks.stream().filter(GenCheckResultDto::needsRegeneration).map(GenCheckResultDto::name).toList();
        return failing.isEmpty() ? null : "The last run_checks still fails: " + failing + ". Fix them, or submit 공개 안 함.";
    }

    /**
     * 제출 뒤 코드가 확정한다: 검사를 다시 돌리고, 바뀐 글마다 숫자, 머리 정보, 소제목, 라벨을 원본과 대조한다(안전망). 어긋나면 공개 안 함으로 내린다.
     * verdict 가 null 이면 에이전트가 판정 없이 끝난 것이다
     */
    public TaskFixResultDto conclude(JsonNode verdict, String undecidedReason, List<GenCheckResultDto> before, TaskFixResultDto.Agent agent, double agentCost) {
        List<GenCheckResultDto> after = scoped(focus, checks.run(task(), Set.of()));
        List<String> reasons = new ArrayList<>();
        String claimed = verdict == null ? null : verdict.path("verdict").asText();
        boolean publish = TaskFixResultDto.PUBLISH.equals(claimed);
        if (verdict == null) reasons.add("에이전트가 판정 없이 끝남: " + undecidedReason);
        else reasons.add("에이전트: " + verdict.path("reason").asText());
        Map<String, TaskFixDocDto> was = new HashMap<>();
        original.docs().forEach(d -> was.put(d.key(), d));
        List<Change> changes = new ArrayList<>();
        for (var d : docs) {
            TaskFixDocDto o = was.get(d.key());
            if (o == null || o.pages().equals(d.pages())) continue;
            String b = String.join("\n\n", o.pages()), n = String.join("\n\n", d.pages());
            String how = "AGENT" + (dateFixed.contains(d.key()) ? "+DATE" : "") + (shapeFixed.contains(d.key()) ? "+SHAPE" : "");
            changes.add(new Change(d.path(), d.language(), how, b, n, TaskFixWorkflowService.diff(b, n)));
            String problem = safetyProblem(o, d, dateFindingFor(d), shapeFixed.contains(d.key()));
            if (problem != null) {
                reasons.add("안전망: " + label(d) + " - " + problem);
                publish = false;
            }
        }
        for (var c : after) {
            if (c.needsRegeneration()) {
                reasons.add("고친 뒤에도 검사 실패: " + c.name() + " - " + c.detail());
                publish = false;
            }
        }
        List<FindingResult> fr = new ArrayList<>();
        Set<Integer> fixed = new LinkedHashSet<>();
        Map<Integer, String> why = new HashMap<>();
        if (verdict != null) {
            verdict.path("fixed").forEach(n -> fixed.add(n.asInt()));
            verdict.path("unfixed").forEach(u -> why.put(u.path("finding").asInt(), u.path("why").asText()));
        }
        for (int i = 0; i < findings.size(); i++) fr.add(findingResult(i, fixed.contains(i + 1), why.get(i + 1)));
        String finalVerdict = publish ? TaskFixResultDto.PUBLISH : TaskFixResultDto.HIDE;
        if (verdict != null && !publish && TaskFixResultDto.PUBLISH.equals(claimed)) reasons.add("에이전트는 공개 후보라 했으나 코드 확정에서 공개 안 함으로 내림");
        TaskFixResultDto.Agent a = new TaskFixResultDto.Agent(agent.runId(), agent.steps(), agent.toolCalls(), agent.inputTokens(), agent.outputTokens(), agentCost, claimed, verdict != null, undecidedReason);
        return new TaskFixResultDto(finalVerdict, reasons, changes, fr, before, after, rewrites, agentCost + rewriteCost, verdict == null && undecidedReason != null && undecidedReason.contains("budget"), a);
    }

    private FindingResult findingResult(int i, boolean claimedFixed, String why) {
        TaskFixFindingDto f = findings.get(i);
        if (f.kind().way() == FixKindDto.Way.NONE) return new FindingResult(f.kind(), f.file(), f.kind().way(), TaskFixResultDto.REFUSED, "코드나 다시 쓰기로 못 고침(정답, 사례, CSV, 함정 설계, 새 사실)" + (why == null ? "" : ": " + why));
        if (!claimedFixed) return new FindingResult(f.kind(), f.file(), f.kind().way(), TaskFixResultDto.UNFIXED, why == null ? "에이전트가 고치지 못했다고 함" : why);
        List<TaskFixDocDto> targets = docs.stream().filter(d -> f.file().isBlank() ? !d.pseudo() : TaskFixWorkflowService.matches(d, f.file())).toList();
        if (f.kind().way() == FixKindDto.Way.CODE) {
            List<String> left = f.kind() == FixKindDto.SOURCES ? TaskFixCheckService.sourceProblems(task()) : TaskFixCheckService.remaining(f.kind(), task(), targets);
            if (!left.isEmpty()) return new FindingResult(f.kind(), f.file(), f.kind().way(), TaskFixResultDto.UNFIXED, "고쳤다고 했으나 검사에 남음: " + String.join(" / ", left));
            return new FindingResult(f.kind(), f.file(), f.kind().way(), TaskFixResultDto.FIXED, "에이전트가 고침, 검사 통과");
        }
        Map<String, TaskFixDocDto> was = new HashMap<>();
        original.docs().forEach(d -> was.put(d.key(), d));
        boolean changed = targets.stream().anyMatch(d -> was.get(d.key()) != null && !was.get(d.key()).pages().equals(d.pages()));
        return changed ? new FindingResult(f.kind(), f.file(), f.kind().way(), TaskFixResultDto.FIXED, "에이전트가 고침")
                : new FindingResult(f.kind(), f.file(), f.kind().way(), TaskFixResultDto.UNFIXED, "고쳤다고 했으나 그 글에 바뀐 곳이 없음");
    }

    /** 바뀐 글이 원본과 다른 사실을 담는지: 숫자, 머리 정보 줄, 소제목, 라벨. 문제 없으면 null */
    private static String safetyProblem(TaskFixDocDto before, TaskFixDocDto after, boolean dateAllowed, boolean shapeFixed) {
        if (!dateAllowed && !dates(before.pages()).equals(dates(after.pages()))) return "지적이 없는 문서의 날짜(작성일, 기한, 본문 날짜)가 원본과 다름";
        if (!shapeFixed && !withoutDates(facts(before.pages())).equals(withoutDates(facts(after.pages())))) return "숫자가 원본과 다름";
        return dateAllowed ? null : TaskFixGuardService.problem(withoutHeadingNumbers(before.pages()), withoutHeadingNumbers(after.pages()));
    }

    /** 이 글에 DATE 지적이 있는가(지적의 대상이 비어 있으면 모든 문서) */
    private boolean dateFindingFor(TaskFixDocDto d) {
        return findings.stream().anyMatch(f -> f.kind() == FixKindDto.DATE && (f.file().isBlank() || TaskFixWorkflowService.matches(d, f.file())));
    }

    private static Set<String> dates(List<String> pages) {
        return BizNumbersService.dates(String.join("\n", pages));
    }

    private static Set<String> withoutDates(Set<String> facts) {
        Set<String> out = new LinkedHashSet<>(facts);
        out.removeIf(f -> f.startsWith("date:"));
        return out;
    }

    // ---- 공용 ----

    /** 글의 사실 값: 숫자와 날짜(날짜는 숫자 비교에서 빠지므로 따로 담는다) */
    static Set<String> facts(List<String> pages) {
        Set<String> out = new LinkedHashSet<>(TaskFixWorkflowService.numbersOf(pages));
        BizNumbersService.dates(String.join("\n", pages)).forEach(d -> out.add("date:" + d));
        return out;
    }

    private void check(TaskFixDocDto before, List<String> after) {
        check(before, after, before.pages());
    }

    /** headingsBefore: 소제목을 대조할 원래 글(번호를 다시 매긴 글은 번호를 뺀 것) */
    private void check(TaskFixDocDto before, List<String> after, List<String> headingsBefore) {
        Set<String> was = facts(before.pages());
        Set<String> now = facts(after);
        if (!was.equals(now)) {
            Set<String> added = new LinkedHashSet<>(now);
            added.removeAll(was);
            Set<String> lost = new LinkedHashSet<>(was);
            lost.removeAll(now);
            throw new AgentToolException("Refused: the numbers or dates would change (new: " + added + ", lost: " + lost + "). Facts must stay as they are; use fix_dates for date problems");
        }
        String problem = TaskFixGuardService.problem(headingsBefore, after);
        if (problem != null) throw new AgentToolException("Refused: " + problem);
    }

    private static final Pattern HEADING_NUMBER = Pattern.compile("(?m)^(\\s*#{1,6}\\s+)\\d+\\.\\s+");

    private static List<String> withoutHeadingNumbers(List<String> pages) {
        return pages.stream().map(p -> HEADING_NUMBER.matcher(p).replaceAll("$1")).toList();
    }

    private void apply(Map<String, List<String>> next) {
        for (int i = 0; i < docs.size(); i++) {
            List<String> pages = next.get(docs.get(i).key());
            if (pages != null) docs.set(i, docs.get(i).withPages(pages));
        }
        fresh = false;
    }

    private static void refuseProtected(TaskFixDocDto d) {
        if (PROTECTED_PATH.matcher(d.path()).find()) {
            throw new AgentToolException(d.path() + " is the answer key, a hidden case, answer code or CSV data, which cannot be edited. Only documents, description, requirements and question texts can be changed");
        }
    }

    private List<TaskFixDocDto> variants(String file, String language) {
        String f = file.strip();
        List<TaskFixDocDto> found = docs.stream().filter(d -> TaskFixWorkflowService.matches(d, f) && (language == null || d.language().equalsIgnoreCase(language.strip()))).toList();
        if (!found.isEmpty()) return found;
        if (PROTECTED_PATH.matcher(f).find()) throw new AgentToolException(f + " is not editable (answer key, hidden case, answer code or CSV data). Editable texts: " + docs.stream().map(TaskFixDocDto::path).distinct().toList());
        throw new AgentToolException("No such text: " + file + (language == null ? "" : " [" + language + "]") + ". Texts: " + docs.stream().map(TaskFixDocDto::path).distinct().toList());
    }

    private static String label(TaskFixDocDto d) {
        return d.path() + (d.language().isEmpty() ? "" : "[" + d.language() + "]");
    }

    private static String names(List<TaskFixDocDto> list) {
        return String.join(", ", list.stream().map(TaskFixToolService::label).toList());
    }

    private static List<String> lines(String s) {
        return new ArrayList<>(List.of(s.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)));
    }

    /** 쪽 사이에 "--- N쪽 ---" 줄을 끼운 줄 목록(read_doc 의 줄 번호 기준) */
    private static List<String> flat(List<String> pages) {
        List<String> out = new ArrayList<>();
        for (int p = 0; p < pages.size(); p++) {
            if (p > 0) out.add("--- " + (p + 1) + "쪽 ---");
            out.addAll(lines(pages.get(p)));
        }
        return out;
    }

    /** flat 의 줄 번호(1부터)가 가리키는 [쪽 번호, 그 쪽 안 줄 위치(0부터)]. 쪽 구분줄이면 그 쪽의 맨 앞, 끝을 넘으면 마지막 쪽의 끝 */
    private static int[] locate(List<String> pages, int lineNo) {
        int cur = 1;
        for (int p = 0; p < pages.size(); p++) {
            if (p > 0) {
                if (cur == lineNo) return new int[] {p, 0};
                cur++;
            }
            int n = lines(pages.get(p)).size();
            if (lineNo < cur + n) return new int[] {p, lineNo - cur};
            cur += n;
        }
        int last = pages.size() - 1;
        return new int[] {last, lines(pages.get(last)).size()};
    }

    private static String around(List<String> pages, String needle) {
        for (String p : pages) {
            int i = p.indexOf(needle);
            if (i >= 0) return p.substring(Math.max(0, i - 80), Math.min(p.length(), i + needle.length() + 80)).replace('\n', ' ');
        }
        return needle;
    }

    private static List<String> headingsOf(TaskFixDocDto d) {
        List<String> out = new ArrayList<>();
        d.pages().forEach(p -> out.addAll(PdfMarkdownService.headings(p)));
        return out;
    }

    private static String normalize(String heading) {
        return heading.replaceFirst("^\\s*#+\\s*", "").replace("**", "").replaceFirst("^\\d+[.)]\\s*", "").strip();
    }

    private static String squash(String s) {
        return s.toLowerCase().replaceAll("\\s+", "");
    }

    private static int count(String hay, String needle) {
        int c = 0, i = 0;
        while ((i = hay.indexOf(needle, i)) >= 0) {
            c++;
            i += needle.length();
        }
        return c;
    }
}
