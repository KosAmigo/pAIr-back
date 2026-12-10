package com.pair.domain.taskgen.dto;

/** 평가 세트 실행 요청: resource 는 클래스패스 평가 세트 파일(비우면 taskfix/eval-18.json), options 는 비우면 기본값 */
public record TaskFixEvalRequest(String resource, TaskFixOptionsDto options) {}
