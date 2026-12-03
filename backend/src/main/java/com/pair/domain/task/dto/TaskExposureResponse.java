package com.pair.domain.task.dto;

import java.time.Instant;
import java.util.List;

import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskExposureService;

/**
 * 관리자용 은퇴 목록. 노출 많음(WARN, 곧 빠질 과제)·교체 필요(HIGH)·은퇴한 과제만, 회사 수 많은 순. 회사 이름은 없다.
 * freshInSlot: 같은 칸(track + format + minutes)에서 노출이 LOW 이면서 회차에 쓸 수 있는(공개 실전) 과제 수.
 * retired: 자동 은퇴로 숨겨진 실전 과제(숨김 상태이고 자가진단 복사본이 있다), retiredAt: 그 복사본을 만든 시각(은퇴 시각), selfTaskCode: 옮긴 자가진단 과제 code(없으면 null)
 */
public record TaskExposureResponse(int warnCompanies, int highCompanies, List<Item> items) {

    public record Item(String code, String title, String track, Task.Format format, int minutes,
            TaskExposureService.Level exposure, int exposureCompanies, Instant lastUsedAt, Task.Status status, int freshInSlot,
            boolean retired, Instant retiredAt, String selfTaskCode) {}
}
