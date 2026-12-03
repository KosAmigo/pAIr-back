package com.pair.domain.task.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.exam.dto.ExamSessionClosedDto;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.global.config.ExamProperties;

/**
 * 자동 은퇴: 실전 회차가 닫힐 때마다, 그 회차에 들어간 기준 과제의 노출을 다시 세서 교체 필요(HIGH, 5곳 이상)인 공개 과제를 숨긴다(언어판 함께).
 * 숨김은 새 회차 후보에서만 빠지고, 이미 회차에 넣은 과제는 그 회차에서 그대로 쓰인다.
 * 은퇴한 실전 과제는 자가진단 복사본(usage SELF, 원본을 가리킴, 언어판 함께)을 만들어 연습용으로 공개한다.
 * 원본의 용도는 바꾸지 않는다(exam_session_tasks 가 (task_id, usage)로 참조한다). 내용은 원본에서 읽으므로 회차·감독 정보는 따라가지 않는다.
 * 회차를 닫는 트랜잭션이 커밋된 뒤 따로 처리하고, 실패해도 회차 종료에는 영향이 없다(로그만 남긴다).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TaskExposureAutoService {

    static final String SELF_SUFFIX = "-self";

    private final TaskConsoleService console;
    private final TaskExposureService exposures;
    private final TaskRepository records;
    private final ExamSessionRepository sessions;
    private final GeneratedTaskRepository ids;
    private final Clock clock;
    private final ExamProperties props;
    private final PlatformTransactionManager txManager;

    /** 회차를 닫는 쪽이 트랜잭션 밖에서 알리면(fallbackExecution) 바로, 안에서 알리면 커밋 뒤에 처리한다 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSessionClosed(ExamSessionClosedDto event) {
        if (!props.taskExposure().auto().enabled()) return;
        try {
            TransactionTemplate tx = new TransactionTemplate(txManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            List<String> retired = tx.execute(status -> retireForSession(event.sessionId()));
            if (retired != null && !retired.isEmpty()) log.info("회차 {} 종료: 노출 5곳 이상 자동 은퇴 {}", event.sessionId(), retired);
        } catch (RuntimeException e) {
            log.error("회차 {} 종료 뒤 과제 자동 은퇴 실패(회차 종료에는 영향 없음)", event.sessionId(), e);
        }
    }

    /** 그 회차에 들어간 기준 과제만 검사해서 HIGH 이면서 공개(OPEN)인 실전 과제를 은퇴시킨다. 은퇴한 기준 과제 code 목록 */
    @Transactional
    public List<String> retireForSession(long sessionId) {
        ExamSession session = sessions.findById(sessionId).orElse(null);
        if (session == null) return List.of();
        Set<Long> baseIds = new LinkedHashSet<>();
        for (Task t : records.findAllById(session.getTaskIds())) baseIds.add(t.groupId());
        if (baseIds.isEmpty()) return List.of();
        Map<Long, TaskExposureService.Exposure> exposure = exposures.byBaseTask(null);
        List<String> retired = new ArrayList<>();
        for (Task base : records.findAllById(baseIds)) {
            var e = exposure.get(base.getId());
            if (e == null || e.level() != TaskExposureService.Level.HIGH) continue;
            if (base.getUsage() != Task.Usage.LIVE || base.getStatus() != Task.Status.OPEN) continue;
            retire(base, e.companies());
            retired.add(base.getCode());
        }
        return retired;
    }

    private void retire(Task base, int companies) {
        console.changeStatus(base.getCode(), Task.Status.HIDDEN);  // 언어판도 같이 숨는다
        log.info("노출 {}곳 이상 자동 은퇴: 과제 {} 숨김", companies, base.getCode());
        copyToSelf(base);
    }

    /** 기준 과제와 언어판의 자가진단 복사본을 만들어 공개한다. 이미 복사본이 있는 것은 다시 만들지 않는다 */
    private void copyToSelf(Task base) {
        List<Task> variants = records.findByBaseTaskId(base.getId());
        List<Long> sources = new ArrayList<>();
        sources.add(base.getId());
        variants.forEach(v -> sources.add(v.getId()));
        Set<Long> copied = new LinkedHashSet<>();
        Long baseCopyId = null;
        for (Task c : records.findByParentTaskIdIn(sources)) {
            if (c.getUsage() != Task.Usage.SELF) continue;
            copied.add(c.getParentTaskId());
            if (base.getId().equals(c.getParentTaskId())) baseCopyId = c.getId();
        }
        if (baseCopyId == null) baseCopyId = records.save(selfCopy(base, null)).getId();
        for (Task v : variants) {
            if (!copied.contains(v.getId())) records.save(selfCopy(v, baseCopyId));
        }
    }

    private Task selfCopy(Task original, Long baseCopyId) {
        String code = original.getCode();
        if (code.length() + SELF_SUFFIX.length() > 50) code = code.substring(0, 50 - SELF_SUFFIX.length());
        Task c = new Task(ids.nextTaskId(), code + SELF_SUFFIX, original.getTitle(), original.getTrack(), original.getTimeLimitMin(),
                Task.Usage.SELF, Task.Status.OPEN, original.getId(), original.getCreatedBy(), clock.instant());
        c.setCard(original.getSummary(), original.getCategory(), original.getDifficulty());
        c.setBaseTaskId(baseCopyId);
        return c;
    }
}
