package com.pair.domain.taskgen.entity;

import java.util.List;

/** 과제 생성 작업의 단계 키(task_gen_jobs.step_key). 이름은 화면에 그대로 보이는 말이다 */
public enum GenStep {
    BLUEPRINT("설계도", Group.BUILD),
    WRITING("글", Group.BUILD),
    CODE("시작 코드", Group.BUILD),
    QUESTIONS("문항", Group.BUILD),
    ANSWER("정답", Group.BUILD),
    CASES("사례", Group.BUILD),
    FILLER("관련 자료", Group.BUILD),
    CODE_CHECK("코드 검사", Group.CHECK),
    GATE("AI 검사", Group.CHECK),
    /** 저장 직전 남은 코드 검사 실패를 과제 수정 에이전트가 고치는 중(켜 둔 직군만, 단계 계획에는 없고 그때만 나온다) */
    FINAL_FIX("마무리 수정", Group.CHECK),
    SOLO("AI 단독 풀이", Group.CHECK),
    TRANSLATE("세 언어 번역", Group.CHECK),
    SAVE("저장", Group.SAVE);

    /** 단계 묶음: 만들기, 확인, 저장 */
    public enum Group { BUILD, CHECK, SAVE }

    private static final List<GenStep> DEV = List.of(BLUEPRINT, WRITING, CODE, ANSWER, FILLER, CODE_CHECK, GATE, SOLO, TRANSLATE, SAVE);
    /** 출력 비교형 DEV: 사례 단계가 더해진다 */
    private static final List<GenStep> DEV_OUTPUT = List.of(BLUEPRINT, WRITING, CODE, ANSWER, CASES, FILLER, CODE_CHECK, GATE, SOLO, TRANSLATE, SAVE);
    private static final List<GenStep> BIZ = List.of(BLUEPRINT, FILLER, WRITING, QUESTIONS, ANSWER, CODE_CHECK, GATE, SOLO, SAVE);

    private final String label;
    private final Group group;

    GenStep(String label, Group group) {
        this.label = label;
        this.group = group;
    }

    public String label() {
        return label;
    }

    public Group group() {
        return group;
    }

    /** 직군(BIZ 면 비개발, 아니면 개발)의 단계 계획: 실제 도는 순서 */
    public static List<GenStep> plan(String track) {
        return plan(track, false);
    }

    /** outputMode: 개발 과제를 출력 비교형으로 만드는가(pair.taskgen.dev.output-mode). 비개발이면 상관없다 */
    public static List<GenStep> plan(String track, boolean outputMode) {
        if ("BIZ".equals(track)) return BIZ;
        return outputMode ? DEV_OUTPUT : DEV;
    }

    /** 이름으로 찾는다. 계획에 없는 이름(품질 게이트 검사 단계 등)이면 null */
    public static GenStep find(String name) {
        for (GenStep s : values()) if (s.name().equals(name)) return s;
        return null;
    }
}
