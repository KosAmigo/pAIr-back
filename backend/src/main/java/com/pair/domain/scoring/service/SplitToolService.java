package com.pair.domain.scoring.service;

import static com.pair.domain.agent.service.AgentTextService.DEFAULT_LIMIT;
import static com.pair.domain.agent.service.AgentTextService.clip;
import static com.pair.domain.agent.service.AgentTextService.oneLine;
import static com.pair.domain.agent.service.AgentTextService.optInt;
import static com.pair.domain.agent.service.AgentTextService.req;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.agent.service.CalcToolService;
import com.pair.domain.agent.service.ReviewToolService;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.agent.service.AgentTextService;
import com.pair.domain.agent.service.AttemptToolService;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.scoring.dto.SplitMaterialDto;

/**
 * 판정 갈림 조사 에이전트의 읽기 전용 도구(응시 기록 묶음. 비개발은 자료 읽기, 계산도 더함). 한 응시의 기록(SplitMaterialDto)을 받아 만든다. 기록을 고치지 않고, 돌려주는 글은 응시자와 AI 가 쓴 자료일 뿐이다.
 * source(인용의 출처 이름)를 글로 바꾸는 text() 는 인용 확인(글자 그대로 있는지)에도 쓴다
 */
public final class SplitToolService {

    private static final int MAX_MATCHES = 30;
    static final Pattern TURN =Pattern.compile("^#?T?(\\d+)$");
    private static final Pattern FOLLOW_UP = Pattern.compile("^후속\\s*Q?(\\d+)$");

    public static final String EVENTS = "이벤트 요약";
    public static final String FACTS = "코드 사실";
    public static final String RUN = "실행 결과";

    private SplitToolService() {
    }

    /** 비개발이면 자료를 찾고 세는 도구(search_text, csv_query)와 calc 를 더 받는다. 숫자 판단을 머리로 세지 않게 하려는 것 */
    public static List<AgentToolDto> tools(SplitMaterialDto m) {
        List<AgentToolDto> out = new ArrayList<>(recordTools(m));
        if (!m.dev()) {
            out.addAll(ReviewToolService.lookupTools(new ReviewMaterialDto(m.materials()), "Use read_material to see the files."));
            out.add(CalcToolService.tool(m.materials()));
        }
        return out;
    }

    /** tools 가 넘기는 도구 묶음의 이름 */
    public static List<String> toolsets(SplitMaterialDto m) {
        return m.dev() ? List.of("record") : List.of("record", "material", "calc");
    }

    private static List<AgentToolDto> recordTools(SplitMaterialDto m) {
        return List.of(
                new AgentToolDto("read_transcript",
                        "Read the chat between the candidate and the AI as numbered turns (#T01 user, #T02 ai, ...). Attachments the candidate added appear as a '첨부:' line under the user turn. Optionally limit to turns fromTurn..toTurn (inclusive).",
                        "{\"type\":\"object\",\"properties\":{\"fromTurn\":{\"type\":\"integer\",\"minimum\":1},\"toTurn\":{\"type\":\"integer\",\"minimum\":1}},\"additionalProperties\":false}",
                        a -> transcript(m, optInt(a, "fromTurn"), optInt(a, "toTurn"))),
                new AgentToolDto("search_transcript",
                        "Find a phrase in the chat (case and whitespace ignored). Returns the turn number, who spoke and a snippet for up to " + MAX_MATCHES + " matches.",
                        "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"],\"additionalProperties\":false}",
                        a -> search(m, req(a, "query"))),
                new AgentToolDto("read_events",
                        "Read the work events in order with their times: saves, builds, test runs (how many passed or failed), AI edit proposals applied or rejected, first valid result, submit.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                        a -> ScoringService.eventSummary(m.events(), m.startedAt())),
                new AgentToolDto("list_files",
                        "List the files of the final submission (dev: marked modified or unchanged from the task start file).",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                        a -> listFiles(m)),
                new AgentToolDto("read_file",
                        "Read one file of the final submission with line numbers. Optionally limit to lines fromLine..toLine (1-based, inclusive).",
                        "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"},\"fromLine\":{\"type\":\"integer\",\"minimum\":1},\"toLine\":{\"type\":\"integer\",\"minimum\":1}},\"required\":[\"path\"],\"additionalProperties\":false}",
                        a -> readFile(m, req(a, "path"), optInt(a, "fromLine"), optInt(a, "toLine"))),
                new AgentToolDto("diff_file",
                        "Line diff of one file between the task start file and the final submission (dev tasks only).",
                        "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}},\"required\":[\"path\"],\"additionalProperties\":false}",
                        a -> diff(m, req(a, "path"))),
                new AgentToolDto("read_run_result",
                        "Read the hidden test run result of the final submission (names and pass or fail only; dev tasks). Says so when there is none.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                        a -> m.runResult() == null ? "(no hidden test result for this attempt)" : m.runResult()),
                new AgentToolDto("read_code_facts",
                        "Read the facts that code counted from the record (number of requests, attachments, applies, runs after apply, kept AI lines, ...). These are exact; do not recount them.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                        a -> m.facts() == null || m.facts().isBlank() ? "(no code facts)" : m.facts()),
                new AgentToolDto("read_follow_up",
                        "Read the follow-up questions and the candidate's answers.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                        a -> followUp(m)),
                new AgentToolDto("read_material",
                        "Task materials given to the candidate (non-dev tasks). Without path it lists the files; with path it reads one with line numbers (fromLine, toLine optional).",
                        "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"},\"fromLine\":{\"type\":\"integer\",\"minimum\":1},\"toLine\":{\"type\":\"integer\",\"minimum\":1}},\"additionalProperties\":false}",
                        a -> material(m, a.path("path").asText(""), optInt(a, "fromLine"), optInt(a, "toLine"))));
    }

    static String transcript(SplitMaterialDto m, Integer from, Integer to) {
        List<ChatTurnStateDto> shown = AgentTextService.turnsInRange(m.turns(), from, to);
        if (shown.isEmpty()) return AgentTextService.noTurnsText(m.turns());
        return clip(ScoringService.transcript(shown, m.startedAt()).stripTrailing(), DEFAULT_LIMIT * 3);
    }

    static String search(SplitMaterialDto m, String query) {
        String q = squash(query);
        if (q.isEmpty()) throw new AgentToolException("query must not be empty");
        StringBuilder sb = new StringBuilder();
        int hits = 0;
        for (ChatTurnStateDto t : m.turns()) {
            String text = t.text() == null ? "" : t.text();
            if (!squash(text).contains(q)) continue;
            if (++hits > MAX_MATCHES) {
                sb.append("...[more matches; use a longer phrase]\n");
                break;
            }
            sb.append("#T").append(ScoringService.pad(t.turn())).append(' ').append("user".equals(t.role()) ? "user" : "ai").append("| ").append(snippet(text, query)).append('\n');
        }
        return hits == 0 ? "(no match in the chat)" : sb.toString().stripTrailing();
    }

    private static String snippet(String text, String query) {
        int at = text.toLowerCase(Locale.ROOT).indexOf(query.strip().toLowerCase(Locale.ROOT));
        if (at < 0) return oneLine(text, 160);
        int from = Math.max(0, at - 60);
        return oneLine(text.substring(from, Math.min(text.length(), at + query.length() + 100)), 200);
    }

    static String listFiles(SplitMaterialDto m) {
        List<String> lines = new ArrayList<>();
        m.files().forEach((path, content) -> {
            if (path.startsWith("logs/") || path.startsWith("자료/")) return;
            String mark = !m.dev() ? "" : content.equals(m.originalFiles().get(path)) ? " (unchanged)" : " (modified)";
            lines.add(path + " (" + content.length() + " chars)" + mark);
        });
        return lines.isEmpty() ? "(no files)" : String.join("\n", lines);
    }

    static String readFile(SplitMaterialDto m, String path, Integer from, Integer to) {
        return AgentTextService.readFile(m.files(), path, from, to, "No such file in the final submission");
    }

    static String diff(SplitMaterialDto m, String path) {
        if (!m.dev()) throw new AgentToolException("diff_file is for dev tasks; read the file with read_file");
        String after = m.files().get(path);
        if (after == null) throw new AgentToolException("No such file in the final submission: " + path);
        String before = m.originalFiles().get(path);
        String diff = AttemptToolService.lineDiff(before == null ? "" : before, after);
        return "--- " + (before == null ? "(not a task start file)" : "task start file") + "\n+++ final file\n" + (diff.isEmpty() ? "(no differences)" : clip(diff, DEFAULT_LIMIT * 2));
    }

    static String followUp(SplitMaterialDto m) {
        if (m.questions().isEmpty()) return "(no follow-up questions)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < m.questions().size(); i++) {
            String ans = i < m.answers().size() && m.answers().get(i) != null ? m.answers().get(i) : "";
            sb.append("후속 Q").append(i + 1).append(". ").append(m.questions().get(i)).append("\nA. ").append(ans.isBlank() ? "(무응답)" : ans).append("\n\n");
        }
        return sb.toString().stripTrailing();
    }

    static String material(SplitMaterialDto m, String path, Integer from, Integer to) {
        if (m.materials().isEmpty()) return "(no task materials)";
        if (path.isBlank()) {
            StringBuilder sb = new StringBuilder();
            m.materials().forEach((p, t) -> sb.append(p).append(" (").append(t.length()).append(" chars)\n"));
            return sb.toString().stripTrailing();
        }
        String text = m.materials().get(path);
        if (text == null) throw new AgentToolException("No such material: " + path + ". Materials: " + clip(String.join(", ", m.materials().keySet()), 1500));
        return AgentTextService.numberedLines(text, from, to, DEFAULT_LIMIT * 2);
    }

    /**
     * 인용의 출처 이름이 가리키는 글. #T03(대화 턴), 후속 Q2(질문과 답), 이벤트 요약, 코드 사실, 실행 결과, 최종 제출 파일 경로, 제공 자료 경로. 알 수 없는 출처면 null
     */
    public static String text(SplitMaterialDto m, String source) {
        String s = source == null ? "" : source.strip();
        Matcher t = TURN.matcher(s);
        if (t.matches()) {
            int n = Integer.parseInt(t.group(1));
            return m.turns().stream().filter(x -> x.turn() == n).map(ChatTurnStateDto::text).findFirst().orElse(null);
        }
        Matcher f = FOLLOW_UP.matcher(s);
        if (f.matches()) {
            int i = Integer.parseInt(f.group(1)) - 1;
            if (i < 0 || i >= m.questions().size()) return null;
            return m.questions().get(i) + "\n" + (i < m.answers().size() && m.answers().get(i) != null ? m.answers().get(i) : "");
        }
        return switch (s) {
            case EVENTS -> ScoringService.eventSummary(m.events(), m.startedAt());
            case FACTS -> m.facts();
            case RUN -> m.runResult();
            default -> m.files().containsKey(s) ? m.files().get(s) : m.materials().get(s);
        };
    }

    /** 공백을 모두 빼고 소문자로: 인용을 기록과 비교할 때 줄바꿈, 들여쓰기 차이를 무시한다 */
    public static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
