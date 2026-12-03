package com.pair.domain.task.service;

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

/**
 * 과제가 여러 회사에 퍼진 정도. 회차에 걸린 과제를 회사로 묶어 센다. 언어판은 기준 과제 하나로 합친다.
 * 다른 회사의 회차 내용은 읽지 않고 "몇 개 회사가 썼는가"만 돌려준다.
 */
@Service
@RequiredArgsConstructor
public class TaskExposureService {

    /** otherCompanyUses: 내 회사를 뺀 회사 수. usedByMyCompany: 내 회사가 (취소하지 않은) 회차에 쓴 적 있음 */
    public record Exposure(int otherCompanyUses, boolean usedByMyCompany) {
        public static final Exposure NONE = new Exposure(0, false);
    }

    private final ExamSessionRepository sessions;
    private final TaskRepository records;

    /** 기준 과제 id 별 노출. 한 번도 안 쓴 과제는 맵에 없다. myCompanyId 가 null 이면(관리자) 모든 회사가 "다른 회사" */
    @Transactional(readOnly = true)
    public Map<Long, Exposure> byBaseTask(Long myCompanyId) {
        Map<Long, Long> baseOf = new HashMap<>();
        for (Task v : records.findByBaseTaskIdNotNull()) baseOf.put(v.getId(), v.getBaseTaskId());
        Map<Long, Set<Long>> companies = new HashMap<>();
        for (var row : sessions.findTaskCompanies()) {
            Long base = baseOf.getOrDefault(row.getTaskId(), row.getTaskId());
            companies.computeIfAbsent(base, k -> new HashSet<>()).add(row.getCompanyId());
        }
        Map<Long, Exposure> out = new HashMap<>();
        companies.forEach((base, set) -> {
            boolean mine = myCompanyId != null && set.contains(myCompanyId);
            out.put(base, new Exposure(set.size() - (mine ? 1 : 0), mine));
        });
        return out;
    }
}
