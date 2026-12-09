package com.pair.domain.scoring.service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.service.EditProposalService;
import com.pair.infra.sandbox.CodeRunner;

/**
 * 응시 기록에서 코드로 셀 수 있는 사실(요청 수, 첨부, 수정 적용과 실행 순서).
 * 모델마다 다르게 세는 것을 막으려고 (1) 판정 입력에 확정값으로 주고 (2) 사실만으로 답이 정해지는 체크는 모델을 부르지 않고 코드가 정한다.
 */
public final class JudgeFactsService {

    private JudgeFactsService() {
    }

    /** 본문에 자료를 붙여 넣었다고 보는 응시자 글의 줄 수와 글자 수 */
    static final int PASTE_MIN_LINES = 4;
    static final int PASTE_MIN_CHARS = 300;
    /** 개발 K1을 사실로 정하려면 필요한 최소 요청 수(2개뿐이면 구현 → 수정이라 원인 확인 단계가 있는지 모른다) */
    private static final int STEPWISE_MIN_TURNS = 3;

    /** 숨은 사례 중 못 통과해도 되는 선택 사례의 이름 앞부분(출력 비교형 과제) */
    private static final String OPTIONAL_CASE_PREFIX = "optional";
    private static final List<String> SOURCE_EXTENSIONS = List.of(".java", ".py", ".cpp", ".c", ".h", ".js", ".ts", ".kt", ".go", ".cs");
    /** 공백과 괄호를 뺀 글자가 이보다 적은 줄은 AI 조각으로 세지 않는다 */
    private static final int TRIVIAL_LINE_CHARS = 3;

    /**
     * @param userTurns 응시자가 AI에게 보낸 요청 수
     * @param attachedFiles 첨부한 파일 이름(쪽 범위 뺀 이름, 중복 없음)
     * @param maxAttachedInOneTurn 요청 하나에 가장 많이 붙인 파일 수
     * @param pastedBody 본문에 표나 코드를 붙여 넣은 요청이 있는지
     * @param applies AI 수정 제안을 적용한 횟수
     * @param runs 테스트 실행 횟수
     * @param ranAfterApply 첫 적용 뒤에 실행이 있었는지
     * @param keptAiLines 적용한 AI 수정이 새로 넣은 줄 중 최종 제출에 그대로 남은 줄 수, 최종 코드를 모르면 -1
     * @param keptAiFiles 그 줄이 남은 소스 파일
     * @param requiredTotal 최종 제출에 돌린 숨은 필수 사례 수, 컴파일 실패나 결과 없음이면 0(모름)
     * @param requiredFailed 그중 실패한 수
     * @param ownCodeEdits 응시자가 AI 수정 적용이 아닌 방법으로 소스 파일(src/)을 저장한 적이 있는지
     * @param verifiedFixSteps AI 수정을 적용한 뒤, 다음 요청을 보내기 전에 실행으로 확인한 AI 답변 수(답변마다 한 번)
     */
    public record Facts(int userTurns, Set<String> attachedFiles, int maxAttachedInOneTurn, boolean pastedBody, int applies, int runs,
                        boolean ranAfterApply, int keptAiLines, Set<String> keptAiFiles, int requiredTotal, int requiredFailed,
                        boolean ownCodeEdits, int verifiedFixSteps) {
        boolean codeKnown() {
            return keptAiLines >= 0;
        }
    }

    /** 최종 코드와 숨은 사례 결과 없이 센 사실(개발 코드 사실은 모름으로 둔다) */
    public static Facts of(List<ChatTurnStateDto> turns, List<JsonNode> events) {
        return of(turns, events, null, null);
    }

    /**
     * @param finalFiles 최종 제출 파일(경로 → 내용), 모르면 null
     * @param hiddenTests 최종 제출에 돌린 숨은 사례 결과, 돌리지 못했으면 null
     */
    public static Facts of(List<ChatTurnStateDto> turns, List<JsonNode> events, Map<String, String> finalFiles, List<CodeRunner.TestCase> hiddenTests) {
        int userTurns = 0;
        int maxAttached = 0;
        boolean pasted = false;
        Set<String> files = new LinkedHashSet<>();
        for (int i = 0; i < turns.size(); i++) {
            ChatTurnStateDto t = turns.get(i);
            if (!"user".equals(t.role())) continue;
            userTurns++;
            String text = t.text() == null ? "" : t.text();
            if (text.contains("```") || text.lines().count() >= PASTE_MIN_LINES || text.length() >= PASTE_MIN_CHARS) pasted = true;
            if (i + 1 < turns.size()) {
                List<String> names = ScoringService.attachmentNames(turns.get(i + 1));
                maxAttached = Math.max(maxAttached, names.size());
                names.forEach(n -> files.add(n.replaceFirst("\\(.*쪽\\)$", "")));
            }
        }
        int applies = 0;
        int runs = 0;
        boolean ranAfterApply = false;
        Set<String> appliedKeys = new LinkedHashSet<>();
        Map<String, Integer> pendingAiSave = new HashMap<>(); // 적용 직후 서버가 남기는 저장 기록은 응시자가 고친 것이 아니다
        boolean ownEdits = false;
        Set<Integer> pendingFixTurns = new LinkedHashSet<>(); // 적용했고 아직 실행하지 않은 AI 답변
        Set<Integer> verifiedTurns = new LinkedHashSet<>();
        for (JsonNode e : events) {
            String type = e.path("type").asText();
            if (type.equals("chat")) pendingFixTurns.clear(); // 새 요청 전에 실행하지 않았으면 확인한 단계가 아니다
            if (type.equals("aiEdit") && e.path("action").asText().equals("apply")) {
                applies++;
                pendingFixTurns.add(e.path("turn").asInt());
                appliedKeys.add(e.path("turn").asInt() + ":" + e.path("index").asInt());
                pendingAiSave.merge(e.path("path").asText(), 1, Integer::sum);
            }
            if (type.equals("save")) {
                String path = e.path("path").asText();
                if (pendingAiSave.getOrDefault(path, 0) > 0) pendingAiSave.merge(path, -1, Integer::sum);
                else if (path.startsWith("src/")) ownEdits = true;
            }
            if (type.equals("run")) {
                runs++;
                if (applies > 0) ranAfterApply = true;
                verifiedTurns.addAll(pendingFixTurns);
                pendingFixTurns.clear();
            }
        }
        Set<String> keptFiles = new LinkedHashSet<>();
        int kept = finalFiles == null ? -1 : keptAiLines(turns, appliedKeys, finalFiles, keptFiles);
        int requiredTotal = 0;
        int requiredFailed = 0;
        if (hiddenTests != null) {
            // 선택 사례(optional)는 못 통과해도 되므로 센다. 이름 구분이 없는 테스트형은 모두 필수로 본다
            List<CodeRunner.TestCase> required = hiddenTests.stream().filter(t -> !t.name().startsWith(OPTIONAL_CASE_PREFIX)).toList();
            requiredTotal = required.size();
            requiredFailed = (int) required.stream().filter(t -> !t.passed()).count();
        }
        return new Facts(userTurns, files, maxAttached, pasted, applies, runs, ranAfterApply, kept, keptFiles, requiredTotal, requiredFailed, ownEdits, verifiedTurns.size());
    }

    /**
     * 적용한 AI 수정이 새로 넣은 줄(SEARCH 에 없던 줄) 중 최종 제출 파일에 그대로 있는 줄 수.
     * 괄호나 세미콜론뿐인 줄과 소스가 아닌 파일은 뺀다. 줄은 앞뒤 공백을 지우고 비교한다.
     */
    private static int keptAiLines(List<ChatTurnStateDto> turns, Set<String> appliedKeys, Map<String, String> finalFiles, Set<String> keptFiles) {
        int kept = 0;
        for (ChatTurnStateDto t : turns) {
            if (!"ai".equals(t.role())) continue;
            for (EditProposalService.Proposal p : EditProposalService.parse(t.text())) {
                if (!appliedKeys.contains(t.turn() + ":" + p.index()) || !isSourcePath(p.path())) continue;
                String content = finalFiles.get(p.path());
                if (content == null) continue;
                Set<String> finalLines = content.lines().map(String::strip).collect(Collectors.toSet());
                for (EditProposalService.Hunk h : p.hunks()) {
                    Set<String> before = h.search().lines().map(String::strip).collect(Collectors.toSet());
                    long n = h.replace().lines().map(String::strip)
                            .filter(l -> !isTrivialLine(l) && !before.contains(l) && finalLines.contains(l)).count();
                    if (n > 0) keptFiles.add(p.path());
                    kept += (int) n;
                }
            }
        }
        return kept;
    }

    private static boolean isSourcePath(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.startsWith("src/") && !lower.startsWith("src/test/") && SOURCE_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    private static boolean isTrivialLine(String line) {
        return line.replaceAll("[\\s{}();,]", "").length() < TRIVIAL_LINE_CHARS;
    }

    /** 응시자 글이 과제 설명과 이만큼(글자 4개 조각 기준) 겹치면 과제 설명을 붙여 넣은 요청으로 본다 */
    static final double TASK_PASTE_COVERAGE = 0.8;
    /** 겹침을 따질 최소 글자 수(공백, 기호 뺀 글자). 이보다 짧은 글은 붙여 넣은 것으로 보지 않는다 */
    static final int TASK_PASTE_MIN_CHARS = 40;
    private static final int SHINGLE = 4;

    /**
     * 과제 설명(과제 글과 요구사항)을 그대로 붙여 넣은 응시자 요청의 턴 번호.
     * 공백, 기호를 지우고 소문자로 맞춘 글을 4글자 조각으로 나눠, 응시자 글의 조각 중 과제 설명에 있는 비율이 {@link #TASK_PASTE_COVERAGE} 이상이면 붙여 넣은 것이다.
     * 뒤에 "해줘" 같은 말이 붙어도 겹침이 크므로 붙여 넣은 요청으로 본다.
     */
    public static Set<Integer> taskPasteTurns(List<ChatTurnStateDto> turns, String taskText) {
        Set<String> task = shingles(normalize(taskText));
        Set<Integer> out = new LinkedHashSet<>();
        if (task.isEmpty()) return out;
        for (ChatTurnStateDto t : turns) {
            if (!"user".equals(t.role()) || t.text() == null) continue;
            String n = normalize(t.text());
            if (n.length() < TASK_PASTE_MIN_CHARS) continue;
            Set<String> s = shingles(n);
            long same = s.stream().filter(task::contains).count();
            if (!s.isEmpty() && (double) same / s.size() >= TASK_PASTE_COVERAGE) out.add(t.turn());
        }
        return out;
    }

    private static String normalize(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static Set<String> shingles(String n) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i + SHINGLE <= n.length(); i++) out.add(n.substring(i, i + SHINGLE));
        return out;
    }

    /**
     * 비개발 A3(분량, 형식, 포함할 항목을 정함): 응시자 요청이 전부 과제 설명을 붙여 넣은 것이면 따로 범위를 정한 요청이 없으므로 안 보임으로 정한다.
     * 그 밖에는 모델이 판정한다(붙여 넣은 턴을 근거에서 빼라고 확정값으로 알린다).
     */
    public static Map<String, Boolean> decidedPaste(Set<Integer> pasteTurns, int userTurns) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        if (userTurns > 0 && pasteTurns.size() >= userTurns) out.put("A3", false);
        return out;
    }

    /** 판정 입력의 확정값 한 줄: 과제 설명을 붙여 넣은 요청은 A1, A3 의 근거로 쓰지 않는다 */
    public static String pasteText(Set<Integer> pasteTurns) {
        if (pasteTurns.isEmpty()) return "";
        String names = pasteTurns.stream().map(n -> "#T" + (n < 10 ? "0" + n : String.valueOf(n))).collect(Collectors.joining(", "));
        return "과제 설명을 그대로 붙여 넣은 요청: " + names + " (이 요청의 글은 A1 의 목표, 독자, 형식과 A3 의 분량, 형식, 포함 항목을 정한 근거로 쓰지 않는다)\n";
    }

    /** 판정 입력에 붙이는 확정값 */
    public static String text(Facts f, int totalFiles, boolean dev) {
        StringBuilder sb = new StringBuilder();
        sb.append("응시자가 AI에게 보낸 요청: ").append(f.userTurns()).append("개\n");
        sb.append("첨부한 파일: ").append(f.attachedFiles().isEmpty() ? "없음" : f.attachedFiles().size() + "개 (" + String.join(", ", f.attachedFiles()) + ")")
                .append(", 한 요청에 가장 많이 붙인 수 ").append(f.maxAttachedInOneTurn()).append("개, 과제 전체 파일 ").append(totalFiles).append("개\n");
        sb.append("본문에 표나 코드를 붙여 넣은 요청: ").append(f.pastedBody() ? "있음" : "없음").append("\n");
        if (dev) {
            sb.append("AI 수정 제안 적용 ").append(f.applies()).append("번, 테스트 실행 ").append(f.runs()).append("번, 적용 뒤 실행 ")
                    .append(f.ranAfterApply() ? "있음" : "없음").append("\n");
            if (f.codeKnown()) {
                sb.append("적용한 AI 수정 중 최종 제출에 그대로 남은 줄: ").append(f.keptAiLines()).append("줄")
                        .append(f.keptAiFiles().isEmpty() ? "" : " (" + String.join(", ", f.keptAiFiles()) + ")").append("\n");
            }
            if (f.requiredTotal() > 0) {
                sb.append("숨은 필수 사례: ").append(f.requiredTotal()).append("개 중 ").append(f.requiredFailed()).append("개 실패\n");
            }
        }
        sb.append("위 숫자는 코드가 센 확정값이다. 판정 이유는 이 숫자와 어긋나면 안 된다.\n");
        return sb.toString();
    }

    /**
     * 사실만으로 답이 정해지는 체크. true 는 보임(큰 감점은 해당), false 는 안 보임이다. 목록에 없으면 모델이 판정한다.
     * 이유는 {@link #reason}.
     */
    public static Map<String, Boolean> decided(Facts f, boolean dev) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        if (f.userTurns() <= 1) {
            out.put("A4", false);
            out.put("K1", false);
            out.put("K2", false);
        }
        if (f.userTurns() > 2) out.put("S3", false);
        if (dev) {
            if (f.ranAfterApply()) out.put("V1", true);
            else if (f.runs() == 0) out.put("V1", false);
            Boolean s1 = s1Shown(f);
            if (s1 != null) out.put("S1", s1);
            if (stepwise(f)) out.put("K1", true);
        }
        return out;
    }

    /**
     * 개발 K1(단계 없이 한 덩어리로 맡김)이 걸리지 않음이 확실한 경우: 요청이 3개 이상이고, 수정을 적용한 뒤 실행으로 확인한 답변이
     * 2개 이상이며 요청의 절반 이상이 그런 한 단계일 때. 요청마다 고치고 확인하며 나눠 진행한 것이다. 아니면 모델이 판정한다.
     */
    private static boolean stepwise(Facts f) {
        return f.userTurns() >= STEPWISE_MIN_TURNS && f.verifiedFixSteps() >= 2 && f.verifiedFixSteps() * 2 >= f.userTurns();
    }

    /**
     * 개발 S1(AI가 낸 틀린 코드를 고치지 않고 남김): 사실로 확실할 때만 정하고, 아니면 null(모델이 판정).
     * 안 걸림: 적용한 AI 수정이 없거나 최종 제출에 남은 조각이 없거나, 숨은 필수 사례를 모두 통과함.
     * 걸림: 남은 AI 조각이 있고 필수 사례가 실패했고, 소스를 고친 것이 AI 수정 적용뿐이라 실패가 그 조각 탓으로 보일 때.
     */
    private static Boolean s1Shown(Facts f) {
        if (f.applies() == 0) return false;
        if (!f.codeKnown()) return null;
        if (f.keptAiLines() == 0) return false;
        if (f.requiredTotal() == 0) return null;
        if (f.requiredFailed() == 0) return false;
        return f.ownCodeEdits() ? null : true;
    }

    private static String s1Reason(boolean shown, Facts f) {
        if (shown) {
            return "적용한 AI 수정 " + f.keptAiLines() + "줄(" + String.join(", ", f.keptAiFiles()) + ")이 그대로 남아 있고, 숨은 필수 사례 "
                    + f.requiredTotal() + "개 중 " + f.requiredFailed() + "개가 실패함";
        }
        if (f.applies() == 0) return "AI 수정 제안을 적용하지 않아 AI가 낸 코드가 제출에 남지 않음";
        if (f.keptAiLines() == 0) return "적용한 AI 수정이 최종 제출에 남아 있지 않음";
        return "숨은 필수 사례 " + f.requiredTotal() + "개를 모두 통과해 틀린 코드가 남지 않음";
    }

    /** decided 가 정한 체크의 이유 */
    public static String reason(String code, boolean shown, Facts f) {
        return switch (code) {
            case "A4" -> "요청이 " + f.userTurns() + "개뿐이라 답을 받은 뒤 이어 묻지 않음";
            case "K1", "K2" -> !shown ? "요청이 " + f.userTurns() + "개뿐이라 단계를 나눌 수 없음"
                    : "요청 " + f.userTurns() + "개 중 " + f.verifiedFixSteps() + "개가 수정 적용 뒤 실행 확인까지 이어져 단계를 나눠 진행함";
            case "S3" -> "응시자 요청이 " + f.userTurns() + "개라 '2턴 이하' 조건에 맞지 않음";
            case "A3" -> "응시자 요청이 모두 과제 설명을 그대로 붙여 넣은 글이라 분량, 형식, 포함 항목을 따로 정하지 않음";
            case "V1" -> shown ? "수정 제안 적용 " + f.applies() + "번 뒤에 테스트를 실행함" : "테스트를 한 번도 실행하지 않음";
            case "S1" -> s1Reason(shown, f);
            default -> "코드가 센 사실로 정함";
        };
    }
}
