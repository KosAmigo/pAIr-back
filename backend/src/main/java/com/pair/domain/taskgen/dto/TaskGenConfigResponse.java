package com.pair.domain.taskgen.dto;

/** 이 서버의 과제 생성 설정. enabled=false 면 생성 API 가 409 로 거절된다(운영 서버) */
public record TaskGenConfigResponse(boolean enabled) {
}
