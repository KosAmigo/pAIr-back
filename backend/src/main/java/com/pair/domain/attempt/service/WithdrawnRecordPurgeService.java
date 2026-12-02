package com.pair.domain.attempt.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.global.config.RetentionProperties;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 탈퇴한 회원의 응시 기록 파기. 탈퇴하면 개인정보만 익명화하고(AuthAccount.withdraw), 응시·채점 기록은 보관 기간(pair.retention.withdrawn-record-days, 기본 1년)
 * 동안 둔 뒤 이 서비스가 내용을 비운다. 한 시간마다(ShedLock 으로 서버 한 대만) 탈퇴한 지 보관 기간이 지난 회원을 찾아 한 명씩 한 트랜잭션으로 처리한다.
 *
 * <p>행을 지우지 않고 <b>내용만 비운다</b>(감독 사진을 파일만 지우고 행에 표시를 남기는 것과 같은 방식). 응시 행, 점수, 크레딧 원장, MMR 기록은 남겨서
 * MMR 다시 계산(RatingService.rebuild)과 통계가 그대로 돈다.
 * <ul>
 *   <li>비우는 것: 채팅 내용·요청, 첨부 글, 편집 코드, 체크포인트 파일·이름, 응시 이벤트 내용, 서술형 답, AI 판정 설명(검사·판정·문항)</li>
 *   <li>리포트: 점수와 메타(총점, 항목별 점수, 과제, 시각)만 남기고 대화 기록·메모·요약·숨은 테스트는 지운다. 갱신 시각은 바꾸지 않는다(MMR 반영 순서가 이 시각을 쓴다)</li>
 *   <li>그 회원의 응시는 지운 것으로 표시해 목록에서 숨긴다(재가입해도 빈 기록이 보이지 않게). 같은 이메일로 보관 기간 안에 재가입하면 기록이 그대로 돌아온다</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawnRecordPurgeService {

    /** 한 번에 처리하는 회원 수 (나머지는 다음 시간에) */
    static final int USERS_PER_RUN = 50;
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

    private final AuthAccountRepository accounts;
    private final AttemptRepository attempts;
    private final AttemptReportRepository reports;
    private final RetentionProperties props;
    private final ObjectMapper json;
    private final EntityManager em;
    private final TransactionTemplate tx;
    private final Clock clock;

    @Value("${pair.retention.purge-enabled:true}")
    private boolean enabled;

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    @SchedulerLock(name = "withdrawnRecordPurge", lockAtMostFor = "PT55M", lockAtLeastFor = "PT50M")
    public void purgeDue() {
        if (!enabled) return;
        try {
            int n = purge(clock.instant());
            if (n > 0) log.info("탈퇴한 회원 {}명의 응시 기록 내용을 비웠습니다", n);
        } catch (RuntimeException e) {
            log.error("탈퇴 회원 응시 기록을 비우지 못했습니다", e);
        }
    }

    /** @return 이번에 비운 회원 수 (한 명이 실패해도 나머지는 계속한다) */
    public int purge(Instant now) {
        Instant cutoff = now.minus(Duration.ofDays(props.withdrawnRecordDays()));
        int done = 0;
        for (AuthAccount due : accounts.findWithdrawnDue(cutoff, PageRequest.of(0, USERS_PER_RUN))) {
            try {
                tx.executeWithoutResult(status -> purgeUser(due.getId(), now));
                done++;
            } catch (RuntimeException e) {
                log.warn("탈퇴한 회원 {} 의 응시 기록을 비우지 못했습니다. 다음 주기에 다시 합니다", due.getId(), e);
            }
        }
        return done;
    }

    private void purgeUser(Long userId, Instant now) {
        AuthAccount account = accounts.findById(userId).orElse(null);
        // 처리하는 사이에 재가입했거나 이미 비웠으면 건드리지 않는다
        if (account == null || !"WITHDRAWN".equals(account.getMemberStatus()) || account.getRecordsPurgedAt() != null) return;
        List<Long> ids = attempts.findIdsByUserId(userId);
        for (int from = 0; from < ids.size(); from += ID_CHUNK) {
            List<Long> chunk = ids.subList(from, Math.min(from + ID_CHUNK, ids.size()));
            for (String sql : BLANK) em.createNativeQuery(sql).setParameter("ids", chunk).executeUpdate();
            scrubReports(chunk);
        }
        // replaceReport·hideAllOfUser 는 영속성 컨텍스트를 비우므로 회원을 다시 읽어 표시한다. 표시를 hideAllOfUser 앞에 두면 그 flush 로 저장된다
        accounts.findById(userId).orElseThrow().markRecordsPurged(now);
        attempts.hideAllOfUser(userId, now);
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
