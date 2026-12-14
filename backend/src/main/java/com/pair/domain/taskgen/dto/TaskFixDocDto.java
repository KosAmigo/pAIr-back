package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 고칠 수 있는 글 한 덩어리. 문서(pages 는 쪽별 마크다운)이거나, path 가 "description"(설명), "requirements"(요구사항, 한 항목이 한 쪽),
 * "question:번호"(문항 문구)인 짧은 글이다. language 는 개발 과제의 언어판(JAVA 등), 비개발은 빈 값. kind 는 비개발 문서 종류(보고서 등), 모르면 빈 값
 */
public record TaskFixDocDto(String path, String language, String kind, List<String> pages) {

    public static final String DESCRIPTION = "description";
    public static final String REQUIREMENTS = "requirements";
    public static final String QUESTION_PREFIX = "question:";

    public TaskFixDocDto {
        language = language == null ? "" : language;
        kind = kind == null || kind.isBlank() ? null : kind;
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    /** 설명, 요구사항, 문항 문구처럼 파일이 아닌 글 */
    public boolean pseudo() {
        return path.equals(DESCRIPTION) || path.equals(REQUIREMENTS) || path.startsWith(QUESTION_PREFIX);
    }

    public boolean requirements() {
        return path.equals(REQUIREMENTS);
    }

    public TaskFixDocDto withPages(List<String> next) {
        return new TaskFixDocDto(path, language, kind, next);
    }

    /** 같은 글인지 가르는 키(경로와 언어판) */
    public String key() {
        return path + "|" + language;
    }
}
