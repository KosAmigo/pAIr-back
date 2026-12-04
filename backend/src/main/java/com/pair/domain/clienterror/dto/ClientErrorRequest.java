package com.pair.domain.clienterror.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 브라우저에서 잡은 오류 한 건. 로그인하지 않아도(오류는 로그인 전에도 난다) 보낼 수 있어서 길이를 모두 제한한다.
 * page 는 화면 주소의 경로만 받는다(주소 뒤의 값에 초대 토큰 같은 비밀이 들어갈 수 있어 프런트도 서버도 지운다).
 */
public record ClientErrorRequest(
        @NotBlank @Size(max = 20) String kind,
        @NotBlank @Size(max = 500) String message,
        @Size(max = 4000) String stack,
        @Size(max = 300) String page,
        @Size(max = 300) String script,
        @Size(max = 200) String userAgent) {}
