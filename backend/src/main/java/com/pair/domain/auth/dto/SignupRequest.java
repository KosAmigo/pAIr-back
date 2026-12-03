package com.pair.domain.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 일반 회원가입. nickname 은 화면에서 필수로 받지만, 닉네임 기능 전 화면과 함께 돌 수 있도록 API 에서는 비워도 된다
 * (비우면 랭킹 참여 전에 마이페이지에서 정한다). 형식은 NicknameService 가 검사한다.
 * termsVersion, privacyVersion 은 화면에서 동의한 이용약관·개인정보 처리방침의 버전(프런트 legalText.ts). 없으면 가입하지 않는다.
 */
public record SignupRequest(
        @NotBlank @Size(max = 50) String name,
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Pattern(regexp = "[0-9]{6}") String code,
        @Size(max = 40) String nickname,
        @NotBlank @Size(max = 20) String termsVersion,
        @NotBlank @Size(max = 20) String privacyVersion) {}
