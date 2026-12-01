package com.pair.domain.task.repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.pair.domain.task.dto.DocumentChunkDto;

/** 메모리에 두는 구현(H2 테스트용, 그리고 DB 에 못 쓸 때 이번 채점만 계산하는 용도). 검색은 Java 코사인 유사도. */
public class MemoryDocumentChunkRepository implements DocumentChunkRepository {

    private final Map<Long, List<DocumentChunkDto>> byFile = new HashMap<>();

    @Override
    public synchronized Map<Long, List<DocumentChunkDto>> find(List<Long> fileIds, boolean withVectors) {
        Map<Long, List<DocumentChunkDto>> out = new TreeMap<>();
        for (Long id : fileIds) {
            List<DocumentChunkDto> rows = byFile.get(id);
            if (rows == null || rows.isEmpty()) continue;
            out.put(id, rows.stream().map(c -> withVectors ? c
                    : new DocumentChunkDto(c.fileId(), c.chunkNo(), c.label(), c.pageNo(), null, c.contentHash(),
                            c.embeddingModel(), c.tokenCount(), null)).toList());
        }
        return out;
    }

    @Override
    public synchronized void replace(long fileId, List<DocumentChunkDto> chunks) {
        List<DocumentChunkDto> sorted = new ArrayList<>(chunks);
        sorted.sort(Comparator.comparingInt(DocumentChunkDto::chunkNo));
        byFile.put(fileId, sorted);
    }

    @Override
    public synchronized List<List<DocumentChunkDto>> nearest(List<Long> fileIds, List<float[]> queries, int k) {
        List<DocumentChunkDto> all = new ArrayList<>();
        for (Long id : fileIds) all.addAll(byFile.getOrDefault(id, List.of()));
        List<List<DocumentChunkDto>> out = new ArrayList<>();
        for (float[] q : queries) {
            double[] sim = new double[all.size()];
            List<Integer> idx = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                idx.add(i);
                sim[i] = cosine(q, all.get(i).embedding());
            }
            idx.sort((a, b) -> Double.compare(sim[b], sim[a])); // 안정 정렬: 동점이면 앞 조각
            out.add(idx.subList(0, Math.min(k, idx.size())).stream().map(all::get).toList());
        }
        return out;
    }

    @Override
    public synchronized void deleteByFiles(List<Long> fileIds) {
        fileIds.forEach(byFile::remove);
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
