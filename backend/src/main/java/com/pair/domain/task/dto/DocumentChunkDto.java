package com.pair.domain.task.dto;

/** embedding·content 는 조회 방식에 따라 null 일 수 있다. pageNo 는 PDF 쪽 단위 조각일 때만 값이 있다. */
public record DocumentChunkDto(long fileId, int chunkNo, String label, Integer pageNo, String content,
        String contentHash, String embeddingModel, Integer tokenCount, float[] embedding) {
    private Object[] parts() {
        return new Object[] {fileId, chunkNo, label, pageNo, content, contentHash, embeddingModel, tokenCount, embedding};
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DocumentChunkDto other && java.util.Arrays.deepEquals(parts(), other.parts());
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.deepHashCode(parts());
    }

    @Override
    public String toString() {
        return "DocumentChunkDto[fileId=" + fileId + ", chunkNo=" + chunkNo + ", label=" + label + ", pageNo=" + pageNo + "]";
    }
}
