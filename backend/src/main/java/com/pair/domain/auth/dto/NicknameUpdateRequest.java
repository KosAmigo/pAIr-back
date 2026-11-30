package com.pair.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 닉네임 정하기·바꾸기. 형식은 NicknameService 가 검사한다 */
public record NicknameUpdateRequest(@NotBlank @Size(max = 40) String nickname) {}
