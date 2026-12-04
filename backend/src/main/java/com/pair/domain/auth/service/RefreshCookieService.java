package com.pair.domain.auth.service;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;

import com.pair.domain.auth.dto.AuthResponse;
import com.pair.global.security.JwtTokens;

/**
 * 갱신 토큰(Refresh Token)을 httpOnly 쿠키로 주고받는다. 스크립트가 읽을 수 없어 XSS 로 7일짜리 토큰을 빼 가지 못한다.
 * SameSite=Strict 라 다른 사이트가 갱신·로그아웃 요청을 일으켜도 쿠키가 붙지 않고, Path=/api/auth 라 다른 API 요청에는 붙지 않는다.
 * 갱신 토큰은 응답 본문에도(AuthResponse.refreshToken 은 JSON 에서 빠진다), 요청 본문으로도 받지 않는다. 쿠키로만 오간다.
 * 쿠키가 없으면(옛 방식으로 localStorage 에 토큰을 들고 있던 사용자 등) 갱신할 수 없어 다시 로그인해야 한다.
 */
public final class RefreshCookieService {
    public static final String NAME = "pair_refresh";
    static final String PATH = "/api/auth";

    private RefreshCookieService() {
    }

    /** 로그인·가입·갱신·초대 수락 응답: 본문과 함께 갱신 토큰 쿠키를 내려보낸다 */
    public static ResponseEntity<AuthResponse> issue(HttpStatus status, AuthResponse body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie(body.refreshToken(), JwtTokens.REFRESH_LIFETIME.toSeconds()).toString())
                .body(body);
    }

    /** 로그아웃 응답: 쿠키를 지운다 */
    public static ResponseEntity<Void> cleared() {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", 0).toString()).build();
    }

    /** 요청 쿠키의 갱신 토큰. 없거나 비어 있으면 null */
    public static String tokenOf(String cookie) {
        return cookie == null || cookie.isBlank() ? null : cookie;
    }

    static ResponseCookie cookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(NAME, value).httpOnly(true).secure(true).sameSite("Strict").path(PATH).maxAge(maxAgeSeconds).build();
    }
}
