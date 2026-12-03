package com.pair.domain.task.service;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.ExamProperties;

/**
 * 과제가 여러 회사에 퍼진 정도. 회차에 걸린 과제를 회사로 묶어 센다. 언어판은 기준 과제 하나로 합친다.
 * 다른 회사의 회차 내용은 읽지 않고 "몇 개 회사가 썼는가"만 돌려준다.
 */
@Service
@RequiredArgsConstructor
public class TaskExposureService {

    /** LOW: 기준 미만, WARN: 노출 많음, HIGH: 교체 필요 */
    public enum Level {
        LOW, WARN, HIGH
    }

    /**
     * otherCompanyUses: 내 회사를 뺀 회사 수. usedByMyCompany: 내 회사가 (취소하지 않은) 회차에 쓴 적 있음.
     * companies: 내 회사를 포함한 전체 회사 수, level 은 이 수로 정한다. lastUsedAt: 가장 최근에 회차에 넣은 시각(누구든)
     */
    public record Exposure(int otherCompanyUses, boolean usedByMyCompany, int companies, Level level, Instant lastUsedAt) {
        public static final Exposure NONE = new Exposure(0, false, 0, Level.LOW, null);
    }

    private final ExamSessionRepository sessions;
    private final TaskRepository records;
    private final ExamProperties props;

    /** 회사 수로 단계를 정한다. 기준 이상이면 그 단계(경계 포함) */
    public Level levelOf(int companies) {
        ExamProperties.TaskExposure t = props.taskExposure();
        if (companies >= t.highCompanies()) return Level.HIGH;
        if (companies >= t.warnCompanies()) return Level.WARN;
        return Level.LOW;
    }

    /** 기준 과제 id 별 노출. 한 번도 안 쓴 과제는 맵에 없다. myCompanyId 가 null 이면(관리자) 모든 회사가 "다른 회사" */
    @Transactional(readOnly = true)
    public Map<Long, Exposure> byBaseTask(Long myCompanyId) {
        Map<Long, Long> baseOf = new HashMap<>();
        for (Task v : records.findByBaseTaskIdNotNull()) baseOf.put(v.getId(), v.getBaseTaskId());
        Map<Long, Set<Long>> companies = new HashMap<>();
        Map<Long, Instant> lastUsed = new HashMap<>();
        for (var row : sessions.findTaskCompanies()) {
            Long base = baseOf.getOrDefault(row.getTaskId(), row.getTaskId());
            companies.computeIfAbsent(base, k -> new HashSet<>()).add(row.getCompanyId());
            if (row.getLastUsedAt() != null) lastUsed.merge(base, row.getLastUsedAt(), (a, b) -> a.isAfter(b) ? a : b);
        }
        Map<Long, Exposure> out = new HashMap<>();
        companies.forEach((base, set) -> {
            boolean mine = myCompanyId != null && set.contains(myCompanyId);
            out.put(base, new Exposure(set.size() - (mine ? 1 : 0), mine, set.size(), levelOf(set.size()), lastUsed.get(base)));
        });
        return out;
    }
}
