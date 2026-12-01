package com.pair.domain.task.dto;

/** 글: PDF 는 "--- N쪽 ---" 줄로 쪽을 이은 글 */
public record MaterialFileDto(long fileId, String path, String text) {}
