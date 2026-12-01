package com.pair.domain.task.dto;

/** embedding·content 는 조회 방식에 따라 null 일 수 있다. pageNo 는 PDF 쪽 단위 조각일 때만 값이 있다. */
public record DocumentChunkDto(long fileId, int chunkNo, String label, Integer pageNo, String content,
        String contentHash, String embeddingModel, Integer tokenCount, float[] embedding) {}
