package com.pair.domain.auth.service;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;

import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.dto.RefreshRequest;
import com.pair.global.security.JwtTokens;

/**
 * 갱신 토큰(Refresh Token)을 httpOnly 쿠키로 주고받는다. 스크립트가 읽을 수 없어 XSS 로 7일짜리 토큰을 빼 가지 못한다.
 * SameSite=Strict 라 다른 사이트가 갱신·로그아웃 요청을 일으켜도 쿠키가 붙지 않고, Path=/api/auth 라 다른 API 요청에는 붙지 않는다.
 * 1차: 옛 프런트를 위해 응답 본문의 refreshToken 과 요청 본문 읽기를 남긴다.
 * 2차: 새 프런트가 운영에 나간 뒤 AuthResponse.refreshToken 과 본문 읽기(RefreshRequest)를 뺀다.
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

    /**
     * 요청의 갱신 토큰. 본문에 있으면 본문(옛 프런트, 또는 새 프런트가 localStorage 에 남은 옛 토큰을 쿠키로 옮길 때), 없으면 쿠키.
     * 옛 프런트는 쿠키와 본문을 같은 값으로 보내므로 본문을 먼저 봐도 어긋나지 않는다.
     */
    public static String tokenOf(RefreshRequest body, String cookie) {
        if (body != null && body.refreshToken() != null && !body.refreshToken().isBlank()) return body.refreshToken();
        return cookie == null || cookie.isBlank() ? null : cookie;
    }

    static ResponseCookie cookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(NAME, value).httpOnly(true).secure(true).sameSite("Strict").path(PATH).maxAge(maxAgeSeconds).build();
    }
}
