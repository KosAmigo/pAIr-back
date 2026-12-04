package com.pair.domain.attempt.service;

import java.time.Clock;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptReportHistoryResponse;
import com.pair.domain.attempt.entity.AttemptReportHistory;
import com.pair.domain.attempt.repository.AttemptReportHistoryRepository;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptStateRepository;

import lombok.RequiredArgsConstructor;

/** 다시 채점으로 덮어쓰기 전에 지금 리포트를 이력으로 남기고, 관리자가 이력을 본다 */
@Service
@RequiredArgsConstructor
public class AttemptReportHistoryService {

    /** 이력을 남긴 이유: 다시 채점 */
    public static final String RESCORE = "RESCORE";

    private final AttemptStateRepository store;
    private final AttemptReportRepository reports;
    private final AttemptReportHistoryRepository history;
    private final ObjectMapper mapper;
    private final Clock clock;

    /** 지금 리포트(채점 표를 덮은 최신 모양)를 이력에 한 건 쌓는다. 리포트가 없으면 남길 것이 없다 */
    @Transactional
    public void archive(long attemptId, String reason) {
        JsonNode current = store.readReport(String.valueOf(attemptId));
        if (current == null || current.isNull()) return;
        var updatedAt = reports.findById(attemptId).map(r -> r.getUpdatedAt()).orElse(null);
        String scheme = current.hasNonNull("scheme") ? current.get("scheme").asText() : null;
        Integer total = current.hasNonNull("total") ? current.get("total").asInt() : null;
        history.save(new AttemptReportHistory(attemptId, scheme, total, current.toString(), reason, updatedAt, clock.instant()));
    }

    @Transactional(readOnly = true)
    public List<AttemptReportHistoryResponse> list(long attemptId) {
        return history.findByAttemptIdOrderByIdDesc(attemptId).stream()
                .map(h -> new AttemptReportHistoryResponse(h.getId(), h.getScheme(), h.getTotal(), h.getReason(),
                        h.getReportUpdatedAt(), h.getArchivedAt(), parse(h.getReport())))
                .toList();
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("이전 리포트를 읽지 못했습니다.", e);
        }
    }
}
