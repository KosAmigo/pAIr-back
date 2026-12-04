package com.pair.domain.auth.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * 로그인·가입·갱신 응답. refreshToken 은 응답 본문에 싣지 않는다(@JsonIgnore): httpOnly 쿠키로만 나가서(RefreshCookieService),
 * 스크립트가 응답을 가로채도 갱신 토큰을 읽을 수 없다. 서버 안에서 쿠키를 만들 때만 쓴다.
 */
public record AuthResponse(String token, @JsonIgnore String refreshToken, long expiresIn, UserResponse user) {}
