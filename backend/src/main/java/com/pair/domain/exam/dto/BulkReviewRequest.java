package com.pair.domain.exam.dto;

import com.pair.domain.exam.entity.ProctorEvent;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 묶음 판정: 가까이 이어진 이벤트들(한 묶음)에 같은 판정을 한 번에 남긴다. review 가 null 이면 판정을 지운다 */
public record BulkReviewRequest(@NotEmpty @Size(max = 200) List<@NotNull Long> eventIds, ProctorEvent.Review review,
        @Size(max = 1000) String note) {}
