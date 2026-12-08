package com.pair.domain.attempt.dto;

import java.util.List;
import com.pair.domain.attempt.service.ChatAttachmentService.Ref;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * message: 실제 글자 수 한도는 설정(pair.assistant.max-input-chars, 지금 1000)이고 서비스가 확인한다.
 * 여기는 그 설정을 크게 올려도 걸리지 않도록 넉넉히 잡은 안전망이다.
 * attachments: 한 번에 붙일 수 있는 수는 과제별 설정(기본 5)이라 서비스가 확인하고, 여기는 안전망이다.
 */
public record ChatRequest(
        @NotBlank @Size(max = 10_000) String message,
        @Size(max = 50) List<@Valid Ref> attachments) {}
