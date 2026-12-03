package com.pair.domain.attempt.service;

import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;

/**
 * 응시 한 묶음의 내용(채팅·편집 코드·채점 설명·리포트 대화 기록)을 비운다. 행은 지우지 않고 점수·메타만 남긴다.
 * 탈퇴 회원 파기(WithdrawnRecordPurgeService)와 실전 응시자 파기(ParticipantRecordPurgeService)가 같이 쓴다.
 * 호출하는 쪽이 트랜잭션을 연다.
 *
 * <ul>
 *   <li>비우는 것: 채팅 내용·요청, 첨부 글, 편집 코드, 체크포인트 파일·이름, 응시 이벤트 내용, 서술형 답, AI 판정 설명(검사·판정·문항)</li>
 *   <li>리포트: 점수와 메타(총점, 항목별 점수, 과제, 시각)만 남기고 대화 기록·메모·요약·숨은 테스트는 지운다. 갱신 시각은 바꾸지 않는다(MMR 반영 순서가 이 시각을 쓴다)</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AttemptContentPurgeService {

    /** IN 목록이 너무 길어지지 않게 응시 ID 를 나눠서 처리한다 */
    private static final int ID_CHUNK = 500;
    /** 리포트에서 남기는 최상위 점수·메타 키. 나머지는 지운다 */
    private static final Set<String> REPORT_KEEP = Set.of("version", "attemptId", "taskId", "taskTitle", "taskType", "assistant", "judgeModel",
            "promptVersion", "startedAt", "submittedAt", "durationSec", "chatTurns", "firstValidMinutes", "timeLimitMinutes", "total", "max", "scoringMode");
    /** 리포트 항목(items)에서 남기는 키: 점수만, 검사 근거(checks)는 지운다 */
    private static final Set<String> ITEM_KEEP = Set.of("key", "name", "max", "score");
    /** 응시 ID 목록(:ids)에 딸린 내용을 비운다. 표준 SQL 이라 H2 테스트와 PostgreSQL 에서 같다 */
    private static final List<String> BLANK = List.of(
            "update chat_turns set content = '', request = null where attempt_id in (:ids)",
            "update chat_attachments set sent_text = '' where turn_id in (select turn_id from chat_turns where attempt_id in (:ids))",
            "update attempt_files set content = '' where attempt_id in (:ids)",
            "update checkpoint_files set content = '' where checkpoint_id in (select checkpoint_id from checkpoints where attempt_id in (:ids))",
            "update checkpoints set label = null where attempt_id in (:ids)",
            "update attempt_events set payload = null where attempt_id in (:ids)",
            "update text_answers set content = '' where attempt_id in (:ids)",
            "update judge_verdicts set reason = null where result_id in "
                    + "(select result_id from check_results where scoring_id in (select scoring_id from scorings where attempt_id in (:ids)))",
            "update check_results set reason = null where scoring_id in (select scoring_id from scorings where attempt_id in (:ids))",
            "update question_results set reason = null where scoring_id in (select scoring_id from scorings where attempt_id in (:ids))");

    private final AttemptReportRepository reports;
    private final ObjectMapper json;
    private final EntityManager em;

    /** 이 응시들의 내용을 비운다 */
    public void blank(List<Long> attemptIds) {
        for (int from = 0; from < attemptIds.size(); from += ID_CHUNK) {
            List<Long> chunk = attemptIds.subList(from, Math.min(from + ID_CHUNK, attemptIds.size()));
            for (String sql : BLANK) em.createNativeQuery(sql).setParameter("ids", chunk).executeUpdate();
            scrubReports(chunk);
        }
    }

    private void scrubReports(List<Long> attemptIds) {
        for (AttemptReport r : reports.findAllById(attemptIds)) {
            String scrubbed = scrub(r.getReport());
            if (!scrubbed.equals(r.getReport())) reports.replaceReport(r.getAttemptId(), scrubbed);
        }
    }

    /** 리포트 JSON 에서 점수와 메타만 남긴다. 이미 비운 리포트는 그대로 돌려준다 */
    String scrub(String report) {
        try {
            JsonNode root = json.readTree(report);
            if (!root.isObject()) return "{\"purged\":true}";
            if (root.path("purged").asBoolean(false)) return report;
            ObjectNode out = json.createObjectNode();
            root.fields().forEachRemaining(e -> {
                if (REPORT_KEEP.contains(e.getKey())) out.set(e.getKey(), e.getValue());
            });
            ArrayNode items = out.putArray("items");
            for (JsonNode item : root.path("items")) {
                ObjectNode kept = items.addObject();
                item.fields().forEachRemaining(e -> {
                    if (ITEM_KEEP.contains(e.getKey())) kept.set(e.getKey(), e.getValue());
                });
            }
            out.put("purged", true);
            return json.writeValueAsString(out);
        } catch (JsonProcessingException e) {
            return "{\"purged\":true}";
        }
    }
}
