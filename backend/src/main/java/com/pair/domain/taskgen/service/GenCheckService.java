package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.GenCheckResultDto;

/** 자동 확인 검사 1개. 검사를 더하거나 빼도 생성기 코드는 그대로 둔다 */
public interface GenCheckService<D> {

    String name();

    GenCheckResultDto run(D draft);

    /** 등급: fail(실패하면 다시 생성) 또는 warn(알리기만). 기본은 fail */
    @SuppressWarnings("SameReturnValue") // warn 등급 검사를 둘 수 있게 남겨 둔 확장 지점
    default String level() {
        return GenCheckResultDto.FAIL;
    }

    // 검사 본문에서 쓰는 결과 만들기(이름은 check() 가 채운다)

    static GenCheckResultDto ok(String detail) {
        return new GenCheckResultDto("", true, detail);
    }

    static GenCheckResultDto fail(String detail) {
        return new GenCheckResultDto("", false, detail);
    }

    static GenCheckResultDto warnResult(String detail) {
        return new GenCheckResultDto("", false, detail, GenCheckResultDto.WARN);
    }
}
