package com.pair.domain.compose.dto;

import java.util.List;

import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskExposureService;

/**
 * 빠른 구성이 고른 과제. id 와 code 는 같은 값(과제 code)이고 회차 만들기의 taskIds 에 그대로 넣는다.
 * exposure: 노출 단계(LOW/WARN/HIGH), exposureCompanies: 쓴 회사 수. HIGH 는 그 칸에 다른 후보가 없을 때만 나온다
 */
public record ComposeTaskDto(String id, String code, String title, String summary, String track, Task.Format format, int minutes,
        List<String> competencies, int otherCompanyUses, boolean usedByMyCompany,
        TaskExposureService.Level exposure, int exposureCompanies) {}
