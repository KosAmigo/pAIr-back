package com.pair.domain.scoring.service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.attempt.dto.ChatTurnStateDto;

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

    /**
     * @param userTurns 응시자가 AI에게 보낸 요청 수
     * @param attachedFiles 첨부한 파일 이름(쪽 범위 뺀 이름, 중복 없음)
     * @param maxAttachedInOneTurn 요청 하나에 가장 많이 붙인 파일 수
     * @param pastedBody 본문에 표나 코드를 붙여 넣은 요청이 있는지
     * @param applies AI 수정 제안을 적용한 횟수
     * @param runs 테스트 실행 횟수
     * @param ranAfterApply 첫 적용 뒤에 실행이 있었는지
     */
    public record Facts(int userTurns, Set<String> attachedFiles, int maxAttachedInOneTurn, boolean pastedBody, int applies, int runs,
                        boolean ranAfterApply) {}

    public static Facts of(List<ChatTurnStateDto> turns, List<JsonNode> events) {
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
        for (JsonNode e : events) {
            String type = e.path("type").asText();
            if (type.equals("aiEdit") && e.path("action").asText().equals("apply")) applies++;
            if (type.equals("run")) {
                runs++;
                if (applies > 0) ranAfterApply = true;
            }
        }
        return new Facts(userTurns, files, maxAttached, pasted, applies, runs, ranAfterApply);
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
        }
        return out;
    }

    /** decided 가 정한 체크의 이유 */
    public static String reason(String code, boolean shown, Facts f) {
        return switch (code) {
            case "A4" -> "요청이 " + f.userTurns() + "개뿐이라 답을 받은 뒤 이어 묻지 않음";
            case "K1", "K2" -> "요청이 " + f.userTurns() + "개뿐이라 단계를 나눌 수 없음";
            case "S3" -> "응시자 요청이 " + f.userTurns() + "개라 '2턴 이하' 조건에 맞지 않음";
            case "V1" -> shown ? "수정 제안 적용 " + f.applies() + "번 뒤에 테스트를 실행함" : "테스트를 한 번도 실행하지 않음";
            default -> "코드가 센 사실로 정함";
        };
    }
}
