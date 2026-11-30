package com.pair.domain.auth.dto;

import jakarta.validation.constraints.NotNull;

/** 랭킹 공개 동의(마이페이지). 공개하려면 닉네임이 있어야 한다 */
public record RankingSettingRequest(@NotNull Boolean rankingPublic) {}
