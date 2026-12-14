package com.pair.domain.taskgen.service;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Optional;

/**
 * 모델이 쓴 글 속 날짜를 읽는 공통 도구. 모델 출력은 믿을 수 없는 입력이라 2월 30일, 2026-02-29 같은 값이 섞인다:
 * 정규식을 통과해도 달력에 없는 날짜일 수 있으므로, 날짜를 읽을 때는 항상 여기를 거쳐 못 읽으면 Optional.empty 로 받는다(예외로 작성 단계가 멈추지 않게).
 */
final class DateParseService {

    private DateParseService() {}

    /** 글 속 "N월 N일"(앞이 숫자나 하이픈이 아닌 것): 1 = 월, 2 = 일. 달력에 있는 날인지는 따로 본다 */
    static final java.util.regex.Pattern MONTH_DAY = java.util.regex.Pattern.compile("(?<![\\d-])(1[0-2]|[1-9])월\\s*(3[01]|[12]\\d|[1-9])일");

    /** "yyyy-MM-dd" 를 읽는다. 형식이 틀리거나 달력에 없는 날짜이면 비어 있다 */
    static Optional<LocalDate> iso(String text) {
        if (text == null) return Optional.empty();
        try {
            return Optional.of(LocalDate.parse(text));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    /** 연, 월, 일로 날짜를 만든다. 달력에 없으면(2월 30일 등) 비어 있다 */
    static Optional<LocalDate> of(int year, int month, int day) {
        try {
            return Optional.of(LocalDate.of(year, month, day));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    /** 달력에 있는 "yyyy-MM-dd" 인가 */
    static boolean valid(String text) {
        return iso(text).isPresent();
    }

    /** 날짜의 연도만 year 로 바꾼 "yyyy-MM-dd". 윤일(02-29)이 없는 해로 바꾸면 2월 28일로 보정한다. 읽을 수 없으면 비어 있다 */
    static Optional<String> withYear(String iso, int year) {
        return iso(iso).map(d -> d.withYear(year).toString());
    }
}
