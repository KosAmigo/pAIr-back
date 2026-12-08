package com.pair.domain.rating.exception;

import com.pair.global.error.NotFoundException;

/** 없는 시즌이거나 끝난 시즌의 결과가 아직 없음 */
public class SeasonNotFoundException extends NotFoundException {

    public SeasonNotFoundException(String message) {
        super("SEASON_NOT_FOUND", message);
    }
}
