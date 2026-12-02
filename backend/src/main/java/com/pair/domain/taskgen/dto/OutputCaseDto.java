package com.pair.domain.taskgen.dto;

/**
 * 출력 비교형 개발 과제의 사례 하나(규칙: pAIr-docs 설계/출력_비교형_개발_과제.md 4절).
 *
 * @param name        파일 이름(확장자 없이): sample_N, required_규칙_N, optional_경계_N
 * @param target      어느 규칙·결함·경계를 겨누는지(설계도 계획의 situation)
 * @param targetsFlaw 결함을 겨누는 사례인가(시작 코드에서 출력이 달라야 한다). sample 은 항상 false
 * @param basis       기대 결과를 정하는 근거 문장(설계도 계획). sample 은 비어 있어도 된다
 * @param input       입력 파일(.in) 내용. 사례 단계가 쓴다
 * @param expected    기대 출력(.out). 모델이 쓰지 않고 Java 정답을 실행해서 만든다. 아직 안 만들었으면 null
 */
public record OutputCaseDto(String name, String target, boolean targetsFlaw, String basis, String input, String expected) {

    public static final String SAMPLE = "sample_";
    public static final String REQUIRED = "required_";
    public static final String OPTIONAL = "optional_";

    public boolean sample() {
        return name != null && name.startsWith(SAMPLE);
    }

    public OutputCaseDto withInput(String in) {
        return new OutputCaseDto(name, target, targetsFlaw, basis, in, null);
    }

    public OutputCaseDto withExpected(String out) {
        return new OutputCaseDto(name, target, targetsFlaw, basis, input, out);
    }
}
