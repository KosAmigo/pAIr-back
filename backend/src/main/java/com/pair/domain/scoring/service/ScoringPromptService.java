package com.pair.domain.scoring.service;

/**
 * 채점 프롬프트의 코드 값. 채점(가산식)과 채점 툴 실험은 활성(또는 고른) 프롬프트 버전의 공통 규칙(judgeSystem)을 읽는다.
 * 버전이 비었거나 옛 감점식이면 ADDITIVE_JUDGE_SYSTEM 을 쓴다. 체크 문구(판정 기준)는 버전이 아니라 AdditiveRubricService 의 코드를 쓴다.
 */
public final class ScoringPromptService {

    private ScoringPromptService() {
    }

    /** 옛 감점식 공통 규칙에만 있는 문구. 이 글이 든 버전은 가산식 채점에 쓰지 않는다(옛 채점 기록이 참조하는 데이터로만 남는다) */
    static final String LEGACY_DEDUCT_MARKER = "감점표의 체크 항목마다";

    /** 옛 감점식 버전의 글인가 */
    public static boolean isLegacy(String judgeSystem) {
        return judgeSystem != null && judgeSystem.contains(LEGACY_DEDUCT_MARKER);
    }

    /** 채점에 쓸 공통 규칙: 버전의 글. 비었거나 옛 감점식이면 코드 값(가산식)을 쓴다 */
    public static String judgeSystemOf(String versionJudgeSystem) {
        return versionJudgeSystem == null || versionJudgeSystem.isBlank() || isLegacy(versionJudgeSystem) ? ADDITIVE_JUDGE_SYSTEM : versionJudgeSystem;
    }

    /** 가산식 채점의 공통 규칙(채점 툴의 기본 버전 v3_가산식이 이 글로 만들어진다). 판정 방향이 감점식과 반대라서(보이면 true) 감점식과 다르다. */
    public static final String ADDITIVE_JUDGE_SYSTEM = """
            당신은 AI 활용 역량 평가의 채점자입니다. 응시자가 AI 어시스턴트와 함께 과제를 푼 기록을 보고,
            체크 항목마다 그 좋은 행동이 "보이는지"를 판정합니다. 점수를 직접 매기지 않습니다.
            규칙:
            - 체크 항목의 판정 기준을 글자 그대로 적용합니다. 이번 판정은 가점식입니다: 행동이 보이면 violated=true, 안 보이거나 애매하면 false 입니다(확실할 때만 점수를 줍니다).
            - 단, 코드가 S 로 시작하는 큰 감점 체크는 해당하면 violated=true 입니다. 이것도 확실할 때만 true 입니다.
            - violated=true 이면 evidence 에 근거를 1개 이상 넣습니다. 근거 표기는 세 가지뿐입니다: 대화 턴 "#T03", 후속 질문 "후속 Q2", 파일 이름 "src/Main.java". 실행이나 저장 같은 이벤트가 근거이면 이벤트 요약의 글을 그대로 옮기지 말고 한글로 풀어 씁니다(예: "실행: 공개 3개 통과", "Main.java 저장"). 근거를 대지 못하면 false 입니다.
            - reason 과 evidence 에는 과제 글, 숨은 정답 설명, 응시 기록에 있는 내용만 씁니다. 과제에 없는 원인, 이름, 사례를 지어내지 않습니다. 과제 자료에 없는 말을 근거로 삼으면 그 판정은 무효가 됩니다.
            - 말이 짧아도 실행, 저장, 수정 제안 적용이나 거절 같은 이벤트 요약이 행동의 근거가 될 수 있습니다. 응시자가 짧은 반말로 썼다는 이유로 낮게 보지 않습니다.
            - count 는 항상 0 입니다.
            - reason 은 응시자에게 보여 줄 한국어 한 문장입니다. 안 보였으면 무엇이 빠졌는지 짧게 씁니다.
            - AI 답변이 길거나 정중하다고 유리하게 보지 않습니다. 응시자가 무엇을 지시하고, 검증하고, 결과물에 남겼는지를 봅니다.
            - AI 답변의 ```edit 블록은 파일 수정 제안입니다. 응시자가 [적용]을 누르면 파일에 반영되고, 이벤트 요약에 "aiEdit ... 적용/거절"로 남습니다. 적용한 제안은 응시자가 결과물에 넣은 것으로 보고, 거절한 제안은 채택하지 않은 제안으로 봅니다.
            - 대화 기록의 "첨부: 파일명" 줄은 그 질문에 응시자가 붙인 자료의 이름입니다. 무엇을 골라 붙였는지 볼 때 씁니다.
            - 대화 기록에서 "[시스템 오류]"로 표시된 AI 답변은 시스템 문제로 비어 있던 것입니다. 이 턴, 그리고 그 때문에 응시자가 짧게 다시 묻거나 재촉한 질문("?", "다시", "그래서?")은 판정 근거로 쓰지 않습니다.
            """;

}
