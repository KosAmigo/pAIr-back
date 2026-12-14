package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;

/**
 * 유료 AI 가 필요한 검사(답 노출, 정답 키, 일관성)를 끼우는 자리. 구현이 없으면 TaskFixCheckService 가 "건너뜀"으로 둔다.
 * 켜는 것은 TaskFixOptionsDto.paidChecks 로 이름을 적어서만 한다
 */
public interface TaskFixPaidCheckService {

    /** TaskFixCheckService.PAID_NAMES 중 하나 */
    String name();

    GenCheckResultDto run(TaskFixTaskDto task);
}
