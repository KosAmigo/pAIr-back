package com.pair.domain.announcement.exception;

import com.pair.global.error.NotFoundException;

public class AnnouncementNotFoundException extends NotFoundException {
    public AnnouncementNotFoundException(Long id) {
        super("ANNOUNCEMENT_NOT_FOUND", "없는 공지입니다: " + id);
    }
}
