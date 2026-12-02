package com.pair.domain.taskgen.entity;

import java.util.List;

/** 과제 생성 작업의 단계 키(task_gen_jobs.step_key). 이름은 화면에 그대로 보이는 말이다 */
public enum GenStep {
    BLUEPRINT("설계도", Group.BUILD),
    WRITING("글", Group.BUILD),
    CODE("시작 코드", Group.BUILD),
    QUESTIONS("문항", Group.BUILD),
    ANSWER("정답", Group.BUILD),
    FILLER("관련 자료", Group.BUILD),
    CODE_CHECK("코드 검사", Group.CHECK),
    GATE("AI 검사", Group.CHECK),
    SOLO("AI 단독 풀이", Group.CHECK),
    TRANSLATE("세 언어 번역", Group.CHECK),
    SAVE("저장", Group.SAVE);

    /** 단계 묶음: 만들기, 확인, 저장 */
    public enum Group { BUILD, CHECK, SAVE }

    private static final List<GenStep> DEV = List.of(BLUEPRINT, WRITING, CODE, ANSWER, FILLER, CODE_CHECK, GATE, SOLO, TRANSLATE, SAVE);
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
        return "BIZ".equals(track) ? BIZ : DEV;
    }

    /** 이름으로 찾는다. 계획에 없는 이름(관문 검사 단계 등)이면 null */
    public static GenStep find(String name) {
        for (GenStep s : values()) if (s.name().equals(name)) return s;
        return null;
    }
}
