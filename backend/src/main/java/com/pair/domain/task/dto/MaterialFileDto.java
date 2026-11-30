package com.pair.domain.task.dto;

/** 채점에 쓸 제공 자료 파일 하나: 과제 파일 ID, 경로, 글(PDF 는 "--- N쪽 ---" 줄로 쪽을 이은 글) */
public record MaterialFileDto(long fileId, String path, String text) {}
