package com.pair.domain.task.repository;

import java.util.List;
import java.util.Map;

import com.pair.domain.task.dto.DocumentChunkDto;

/** 운영(PostgreSQL pgvector)은 PgDocumentChunkRepository, 그 밖(H2 테스트)은 MemoryDocumentChunkRepository. 선택은 global/config/DocumentChunkConfig 가 한다. */
public interface DocumentChunkRepository {

    /** 저장된 게 없는 파일은 키가 없다. withVectors 가 false 면 content·embedding 은 null. */
    Map<Long, List<DocumentChunkDto>> find(List<Long> fileIds, boolean withVectors);

    /** 한 트랜잭션. 동시에 같은 파일을 채우다 겹치면 DataAccessException */
    void replace(long fileId, List<DocumentChunkDto> chunks);

    /** 코사인 거리가 가까운 순 k 개. 결과는 검색 벡터 순서와 같고, 각 조각에는 fileId·chunkNo 만 믿을 수 있다. */
    List<List<DocumentChunkDto>> nearest(List<Long> fileIds, List<float[]> queries, int k);

    void deleteByFiles(List<Long> fileIds);
}
