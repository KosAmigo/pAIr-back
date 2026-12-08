package com.pair.domain.taskgen.exception;

import com.pair.global.error.NotFoundException;

/** 과제는 있지만 AI 생성 확인 결과(report.json)가 없음 */
public class TaskGenReportNotFoundException extends NotFoundException {

    public TaskGenReportNotFoundException(String taskCode) {
        super("TASKGEN_REPORT_NOT_FOUND", "AI 생성 확인 결과가 없는 과제입니다: " + taskCode);
    }
}
