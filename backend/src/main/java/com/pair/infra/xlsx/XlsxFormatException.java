package com.pair.infra.xlsx;

import com.pair.global.error.BadRequestException;

/** 올린 엑셀·CSV 파일이 읽을 수 없는 모양임(머리글 없음, 행 수 초과, 따옴표 안 닫힘 등). 메시지는 사용자에게 그대로 보인다 */
public class XlsxFormatException extends BadRequestException {

    public XlsxFormatException(String message) {
        super("XLSX_INVALID", message);
    }
}
