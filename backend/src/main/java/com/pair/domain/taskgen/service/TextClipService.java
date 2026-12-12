package com.pair.domain.taskgen.service;

/** 검사 메시지에 넣을 글을 자르는 공통 도구. 클래스마다 따로 두면 한 곳만 고치는 일이 생긴다 */
final class TextClipService {

    private TextClipService() {}

    /** 앞 max 글자만 남기고 넘으면 …을 붙인다. null 은 빈 글 */
    static String clip(String s, int max) {
        return s == null ? "" : s.length() > max ? s.substring(0, max) + "…" : s;
    }
}
