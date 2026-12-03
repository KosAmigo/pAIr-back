package com.pair.domain.auth.controller;

import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.dto.EmailVerificationRequest;
import com.pair.domain.auth.dto.EmailVerificationResponse;
import com.pair.domain.auth.dto.LoginRequest;
import com.pair.domain.auth.dto.NicknameAvailabilityResponse;
import com.pair.domain.auth.dto.NicknameUpdateRequest;
import com.pair.domain.auth.dto.RankingSettingRequest;
import com.pair.domain.auth.dto.OnboardingEmailVerificationRequest;
import com.pair.domain.auth.dto.PasswordChangeRequest;
import com.pair.domain.auth.dto.ProfileUpdateRequest;
import com.pair.domain.auth.dto.RefreshRequest;
import com.pair.domain.auth.dto.SignupRequest;
import com.pair.domain.auth.dto.UserResponse;
import com.pair.domain.auth.dto.WithdrawalRequest;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.auth.service.LoginAttemptService;
import com.pair.domain.auth.service.RefreshCookieService;
import com.pair.global.error.UnauthorizedException;
import com.pair.global.security.ClientIpResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/** 회원가입·로그인·현재 계정 조회·로그아웃 HTTP API를 제공한다. */
@RestController
@RequestMapping("/api/auth")
@Validated
@RequiredArgsConstructor
public class AuthController {

    private final AuthService auth;
    private final LoginAttemptService loginAttempts;
    private final ClientIpResolver clientIp;

    /** 가입 이메일로 인증 코드를 발송한다. */
    @PostMapping("/email-verifications")
    public ResponseEntity<EmailVerificationResponse> requestEmailVerification(
            @Valid @RequestBody EmailVerificationRequest request) {
        auth.requestEmailVerification(request.email());
        return ResponseEntity.accepted().body(new EmailVerificationResponse("인증 코드를 이메일로 보냈습니다."));
    }

    @PostMapping("/onboarding/email-verifications")
    public ResponseEntity<EmailVerificationResponse> requestOnboardingEmailVerification(
            @RequestHeader(name = "Authorization", required = false) String authorization) {
        auth.requestOnboardingEmailVerification(bearerToken(authorization));
        return ResponseEntity.accepted().body(new EmailVerificationResponse("인증 코드를 이메일로 보냈습니다."));
    }

    @PostMapping("/onboarding/email-verification")
    public ResponseEntity<Void> verifyOnboardingEmail(
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @Valid @RequestBody OnboardingEmailVerificationRequest request) {
        auth.verifyOnboardingEmail(bearerToken(authorization), request.code());
        return ResponseEntity.noContent().build();
    }

    /** 이메일 인증 코드를 확인한 뒤 일반 회원 계정을 만들고 로그인 토큰을 반환한다. */
    @PostMapping("/signup")
    public ResponseEntity<AuthResponse> signup(@Valid @RequestBody SignupRequest request) {
        return RefreshCookieService.issue(HttpStatus.CREATED, auth.signup(request));
    }

    /** 이메일과 비밀번호를 확인하고 새 로그인 세션을 발급한다. 실패가 너무 많으면 429 */
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        AuthResponse response = loginAttempts.guard(request.email(), clientIp.resolve(http), () -> auth.login(request));
        return RefreshCookieService.issue(HttpStatus.OK, response);
    }

    /** bearer 토큰에 연결된 현재 회원 정보를 반환한다. */
    @GetMapping("/me")
    public UserResponse me(@RequestHeader(name = "Authorization", required = false) String authorization) {
        return auth.findUser(bearerToken(authorization))
                .orElseThrow(() -> new UnauthorizedException("로그인이 필요합니다."));
    }

    /** 내 정보 수정(이름). 바뀐 회원 정보를 반환한다. */
    @PatchMapping("/me")
    public UserResponse updateMe(@RequestHeader(name = "Authorization", required = false) String authorization,
            @Valid @RequestBody ProfileUpdateRequest request) {
        return auth.updateProfile(bearerToken(authorization), request);
    }

    /** 닉네임을 쓸 수 있는지. 가입 전에도 부른다(로그인했으면 본인 닉네임은 쓸 수 있다고 본다) */
    @GetMapping("/nicknames/availability")
    public NicknameAvailabilityResponse nicknameAvailability(@RequestParam String nickname,
            @RequestHeader(name = "Authorization", required = false) String authorization) {
        return auth.checkNickname(nickname, bearerToken(authorization));
    }

    /** 닉네임 정하기·바꾸기. 바뀐 회원 정보를 반환한다. */
    @PatchMapping("/me/nickname")
    public UserResponse updateNickname(@RequestHeader(name = "Authorization", required = false) String authorization,
            @Valid @RequestBody NicknameUpdateRequest request) {
        return auth.updateNickname(bearerToken(authorization), request);
    }

    /** 랭킹 공개 동의 켜기·끄기. 바뀐 회원 정보를 반환한다. */
    @PatchMapping("/me/ranking")
    public UserResponse updateRanking(@RequestHeader(name = "Authorization", required = false) String authorization,
            @Valid @RequestBody RankingSettingRequest request) {
        return auth.updateRanking(bearerToken(authorization), request);
    }

    /** Refresh Token(쿠키, 옛 프런트는 본문)을 교체하고 새 토큰을 반환한다. 새 갱신 토큰은 쿠키로 내려간다 */
    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(@Valid @RequestBody(required = false) RefreshRequest request,
            @CookieValue(name = RefreshCookieService.NAME, required = false) String cookie) {
        String token = RefreshCookieService.tokenOf(request, cookie);
        if (token == null) throw new UnauthorizedException("로그인이 만료되었습니다. 다시 로그인해 주세요.");
        return RefreshCookieService.issue(HttpStatus.OK, auth.refresh(token));
    }

    /**
     * Refresh Token과 로그인 세션을 폐기하고 쿠키를 지운다. 그 세션의 Access Token도 바로 무효가 되고 다른 기기는 그대로다.
     * 갱신 토큰이 아예 없으면(쿠키가 이미 만료) 지울 세션이 없으므로 쿠키만 지운다.
     */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@Valid @RequestBody(required = false) RefreshRequest request,
            @CookieValue(name = RefreshCookieService.NAME, required = false) String cookie) {
        String token = RefreshCookieService.tokenOf(request, cookie);
        if (token != null) auth.logout(token);
        return RefreshCookieService.cleared();
    }

    @PatchMapping("/password")
    public ResponseEntity<Void> changePassword(@RequestHeader(name = "Authorization", required = false) String authorization,
            @Valid @RequestBody PasswordChangeRequest request) {
        auth.changePassword(bearerToken(authorization), request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/withdrawal")
    public ResponseEntity<Void> withdraw(@RequestHeader(name = "Authorization", required = false) String authorization,
            @Valid @RequestBody WithdrawalRequest request) {
        auth.withdraw(bearerToken(authorization), request);
        return ResponseEntity.noContent().build();
    }

    private static String bearerToken(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) return null;
        return authorization.substring(7).trim();
    }
}
