package com.pair.domain.scoring.service;

import java.util.List;
import java.util.Map;

import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.ItemResult;

/**
 * 리포트 요약과 코칭 문장을 만드는 모델에게 줄 "체크별 사실". 체크마다 판정 상태, 받은 점수, 이유, 근거 턴을 적어
 * 통과하거나 받은 체크를 감점이나 실수처럼 말하지 않게 한다. 같은 사실을 문장 검증(NarrativeGuardService)에도 쓴다.
 */
public final class ReportFactsService {

    private ReportFactsService() {
    }

    /** 문장 규칙: 요약, 코칭, 평가 프롬프트가 같이 쓴다. 상태 이름은 facts 에 적힌 그대로 */
    public static final String STATUS_RULES = """
            체크 상태 읽는 법(입력의 체크마다 적혀 있습니다):
            - AWARDED(가산식)와 PASSED(감점식)는 잘한 것입니다. 점수를 받았거나 감점이 없었으니 감점, 실수, 부족, 놓침, 안 했다고 쓰지 않습니다.
            - NOT_SHOWN(가산식)은 아직 보이지 않은 행동입니다. "못 했다"고 단정하지 말고 "기록에서 보이지 않았다"로 씁니다. DEDUCTED(감점식)는 감점된 것입니다.
            - SPLIT 은 판정이 엇갈려 일부만 인정된 것입니다. 인정된 만큼은 잘한 점, 나머지는 아쉬운 점으로 씁니다.
            - SKIPPED 는 판정하지 않은 체크라 잘했다고도 못했다고도 쓰지 않습니다. NO_EVIDENCE 는 근거를 대지 못해 점수를 주지 않은 것입니다.
            - 큰 감점(kind=PENALTY)은 DEDUCTED 일 때만 감점입니다. 결과 점수(kind=RESULT)는 코드나 문항 결과로 정해진 것입니다.
            - 입력의 상태와 반대로 말하지 않습니다. 근거를 쓸 때는 입력의 표기(#T05, 후속 Q1, 파일 이름) 그대로 씁니다.
            """;

    /** 상태를 응시자에게 읽히는 말로 */
    static String statusWord(String status) {
        return switch (status) {
            case "AWARDED" -> "받음";
            case "NOT_SHOWN" -> "보이지 않음";
            case "SPLIT" -> "판정 엇갈림, 일부만 인정";
            case "NO_EVIDENCE" -> "근거가 없어 인정 안 함";
            case "SKIPPED" -> "판정하지 않음";
            case "PARTIAL" -> "일부 받음";
            case "PASSED" -> "통과(감점 없음)";
            case "DEDUCTED" -> "감점";
            default -> status;
        };
    }

    /**
     * 체크 한 줄: (역량key) [코드] 이름 / 상태 AWARDED(받음) / 받은 점수 4/5 / 이유 / 근거
     * 감점식이면 "받은 점수" 대신 감점 점수를 적는다. g(R)로 줄이는 체크(kind=SCALE)는 점수 계산용이라 문장 재료에서 뺀다(호출하는 쪽이 거른다).
     */
    static String line(String itemKey, CheckOutcome c, boolean additive) {
        StringBuilder sb = new StringBuilder("- (").append(itemKey).append(") [").append(c.code()).append("] ").append(c.label());
        sb.append(" / 상태 ").append(c.status()).append("(").append(statusWord(c.status())).append(")");
        if (AdditiveRubricService.isPenalty(c.code()) && additive) {
            sb.append(" / 큰 감점 ").append(c.deducted()).append("점 적용 (kind=PENALTY)");
        } else if (additive) {
            sb.append(" / 받은 점수 ").append(c.earned()).append("/").append(c.points()).append(AdditiveRubricService.isResult(c.code()) ? " (kind=RESULT)" : "");
        } else {
            sb.append(" / 감점 ").append(c.deducted()).append("점");
        }
        if (c.reason() != null && !c.reason().isBlank()) sb.append(" / 이유: ").append(c.reason());
        if (c.evidence() != null && !c.evidence().isEmpty()) sb.append(" / 근거: ").append(String.join(", ", c.evidence()));
        return sb.toString();
    }

    /** 리포트의 채점 방식과 결과 R 설명, 체크별 사실 전체. 점수를 계산에만 쓰는 g(R) 줄임 체크는 뺀다 */
    @SuppressWarnings("unchecked")
    public static String facts(Map<String, Object> report) {
        boolean additive = AdditiveRubricService.isAdditive((String) report.get("scheme"));
        StringBuilder sb = new StringBuilder();
        sb.append("채점 방식: ").append(additive ? "가산식 (보인 행동에 점수를 줌. 못 받은 점수는 감점이 아니라 '아직 보이지 않음')" : "감점식 (걸린 체크만 감점)").append("\n");
        Object result = report.get("result");
        if (additive && result instanceof Map<?, ?> r) {
            sb.append("결과 R: ").append(Boolean.TRUE.equals(r.get("known")) ? r.get("ratio") + " (g=" + r.get("g") + ")" : "잴 수 없음").append("\n");
        }
        sb.append("\n[체크별 판정]\n");
        boolean any = false;
        for (ItemResult it : (List<ItemResult>) report.get("items")) {
            for (CheckOutcome c : it.checks()) {
                if (AdditiveRubricService.isScale(c.code())) continue;
                any = true;
                sb.append(line(it.key(), c, additive)).append("\n");
            }
        }
        if (!any) sb.append("(체크 없음)\n");
        return sb.toString();
    }
}
