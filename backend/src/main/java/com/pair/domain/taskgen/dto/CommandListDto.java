package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 설계도의 명령 목록. 이 한 벌로 세 언어의 Main 을 같은 규칙으로 만든다(규칙: pAIr-docs 설계/출력_비교형_개발_과제.md).
 *
 * @param className       만들 객체의 클래스 이름(Java·Python·C++ 모두 같은 이름)
 * @param javaImport      Java 완전한 이름(예: shop.Shop). 기본 패키지 클래스면 null
 * @param pythonModule    Python 모듈 경로(예: shop.shop). null 이면 클래스 이름을 snake_case 로 바꾼 것
 * @param cppHeader       C++ 헤더 경로(예: shop/shop.h). null 이면 snake_case 이름 + .h
 * @param cppDateHeader   날짜 인자가 있을 때 C++ 날짜 타입 헤더(예: shop/date.h). 없으면 null
 * @param cppDateType     C++ 날짜 타입 이름. null 이면 Date. 멤버 순서 (y, m, d) 의 집합 초기화로 만든다
 * @param cppDateTimeType C++ 날짜시각 타입 이름. null 이면 DateTime. 멤버 순서 (y, m, d, h, min)
 * @param constructorArgs 객체를 만들 때 넘길 값(상수)
 * @param commands        명령들
 */
public record CommandListDto(String className, String javaImport, String pythonModule, String cppHeader,
                             String cppDateHeader, String cppDateType, String cppDateTimeType,
                             List<Literal> constructorArgs, List<Command> commands) {

    public enum ArgType { INT, STRING, DATE, DATETIME, BOOL }

    /** ACTION: 출력 없음. QUERY: 결과 한 줄 */
    public enum Kind { ACTION, QUERY }

    /** 반환값을 출력으로 바꾸는 방식. LIST 는 쉼표로 잇고 비면 `-`, NONE 은 반환값을 버리고 `-` */
    public enum Output { INT, BOOL, STRING, LIST, NONE }

    /** 상수 값. value 는 입력 파일과 같은 글자 모양(예: INT 는 1000, DATE 는 2026-03-01) */
    public record Literal(ArgType type, String value) {}

    /** 목록 출력의 순서: 입력된 순서, 이름순(문자열 오름차순), 값 큰 순, 값 작은 순 */
    public enum OrderBy { INPUT, NAME, VALUE_DESC, VALUE_ASC }

    /** 목록 출력 순서. tie: 값 순에서 값이 같을 때의 기준(글, 예: "이름순"). 입력순, 이름순이면 비어도 된다 */
    public record Order(OrderBy by, String tie) {}

    /**
     * @param name   명령 이름(대문자 영어)
     * @param method 부를 메서드 이름(Java camelCase. Python 은 snake_case 로 바꿔 부르고 C++ 는 그대로 부른다)
     * @param output QUERY 일 때 필수, ACTION 이면 쓰지 않는다
     * @param order  output=LIST 일 때 필수(요구사항 끝 문장과 정답 출력 확인을 코드가 한다), 그 밖에는 쓰지 않는다
     */
    public record Command(String name, Kind kind, List<ArgType> args, String method, Output output, Order order) {

        /** 목록 순서 칸 없이 만든다(목록이 아닌 명령, 테스트용) */
        public Command(String name, Kind kind, List<ArgType> args, String method, Output output) {
            this(name, kind, args, method, output, null);
        }
    }
}
