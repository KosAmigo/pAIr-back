package com.pair.infra.sandbox;

import com.pair.global.error.BadRequestException;

/** 코드 분석 동시 실행 자리가 꽉 찼다. 잠시 뒤 다시 시도하면 된다 */
public class DiagnosticsBusyException extends BadRequestException {

    public DiagnosticsBusyException() {
        super("DIAGNOSTICS_BUSY", "코드 분석 요청이 많습니다. 잠시 뒤 다시 시도됩니다.");
    }
}
