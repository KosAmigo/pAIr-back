package com.pair.domain.announcement.dto;

import java.time.Instant;

import com.pair.domain.announcement.entity.Announcement;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** endsAt 이 없으면 관리자가 내릴 때까지 보인다 */
public record AnnouncementRequest(
        @NotBlank @Size(max = 200) String message,
        @NotNull Announcement.Level level,
        @Future Instant endsAt) {}
