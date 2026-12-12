package com.pair.domain.scoring.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;

import com.pair.infra.ai.BatchClient;

import lombok.extern.slf4j.Slf4j;

/**
 * 배치 채점의 한 단계에서 두 흐름(실전 채점 ScoringBatchService, 채점 툴 GraderService)이 같이 쓰는 부분.
 * 상태를 저장하는 방식(작업 행과 임대, 실행 폴더의 파일), 마감 기준, 실패 처리는 흐름마다 달라서 각자 두고,
 * 요청을 모델별 배치로 묶어 보내고 취소하는 일만 여기서 한다.
 */
@Slf4j
public final class BatchRoundService {

    private BatchRoundService() {}

    /**
     * 요청 하나를 그 모델의 묶음에 넣고 묶음 이름을 돌려준다. customId 앞에 idPrefix 를 붙인다(합친 배치에서 작업별로 결과를 나누려는 것).
     */
    public static String add(Map<String, List<BatchClient.Req>> groups, String idPrefix, BatchCallService.Pending p) {
        String group = BatchClient.groupOf(p.kind(), p.model());
        groups.computeIfAbsent(group, k -> new ArrayList<>()).add(new BatchClient.Req(idPrefix + p.customId(), p.body()));
        return group;
    }

    /**
     * 묶음마다 배치를 만들어 묶음 이름 → 배치 ID 로 돌려준다. 하나라도 만들지 못하면 이미 만든 배치를 취소해서
     * 고아 배치(돈만 드는 배치)를 남기지 않고, 원래 예외를 그대로 던진다.
     */
    public static Map<String, String> createAll(BatchClient batch, Map<String, List<BatchClient.Req>> groups) {
        Map<String, String> ids = new LinkedHashMap<>();
        try {
            for (var e : groups.entrySet()) ids.put(e.getKey(), BatchClient.createGroup(batch, e.getKey(), e.getValue()));
        } catch (RuntimeException e) {
            ids.forEach((group, id) -> cancelQuietly(batch, group, id));
            throw e;
        }
        return ids;
    }

    /** 배치를 취소한다. 실패해도 흐름을 멈추지 않고 기록만 남긴다 */
    public static void cancelQuietly(BatchClient batch, String group, String id) {
        try {
            BatchClient.cancelGroup(batch, group, id);
        } catch (RuntimeException ex) {
            log.warn("배치 취소 실패: {} {}", id, ex.getMessage());
        }
    }
}
