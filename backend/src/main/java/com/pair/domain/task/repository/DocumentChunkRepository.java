package com.pair.domain.task.repository;

import java.util.List;
import java.util.Map;

import com.pair.domain.task.dto.DocumentChunkDto;

/**
 * 자료 조각 임베딩 저장소. 운영(PostgreSQL pgvector)은 PgDocumentChunkRepository, 그 밖(H2 테스트)은 MemoryDocumentChunkRepository.
 * 어느 쪽을 쓸지는 global/config/DocumentChunkConfig 가 고른다.
 */
public interface DocumentChunkRepository {

    /**
     * 파일별 저장된 조각(chunkNo 순). 저장된 게 없는 파일은 키가 없다.
     * withVectors 가 false 면 content·embedding 은 null(해시·모델만 비교할 때 가볍게), true 면 모두 채운다.
     */
    Map<Long, List<DocumentChunkDto>> find(List<Long> fileIds, boolean withVectors);

    /** 이 파일의 조각을 모두 지우고 새로 넣는다(한 트랜잭션). 동시에 같은 파일을 채우다 겹치면 DataAccessException */
    void replace(long fileId, List<DocumentChunkDto> chunks);

    /**
     * 검색 벡터마다, 주어진 파일들의 조각 중 코사인 거리가 가장 가까운 k 개(가까운 순). 결과는 검색 벡터 순서와 같고,
     * 각 조각에는 fileId·chunkNo 만 믿을 수 있다.
     */
    List<List<DocumentChunkDto>> nearest(List<Long> fileIds, List<float[]> queries, int k);

    /** 과제를 지우기 전에 그 과제 파일들의 조각을 지운다 */
    void deleteByFiles(List<Long> fileIds);
}
