package com.pair.domain.taskgen.service;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 모델이 한글 낱말 속에 한자 한 글자를 잘못 끼워 쓴 것을 출력 직후 코드가 바꾼다("항目별" → "항목별"). AI 를 부르지 않는다.
 * 한글에 붙은 한자 한 글자(앞이나 뒤가 한글, 한자가 이어 두 글자 이상이면 건드리지 않는다)가 아래 표에 있을 때만 바꾸고, 표에 없는 한자는 그대로 두어 한자 검사가 잡는다.
 */
final class HanSlipService {

    private HanSlipService() {}

    /** 흔한 슬립 한자 → 한글 낱말 속 읽기(일본어 한자꼴 포함) */
    private static final Map<Character, String> TABLE = Map.ofEntries(
            Map.entry('目', "목"), Map.entry('全', "전"), Map.entry('設', "설"), Map.entry('本', "본"), Map.entry('項', "항"), Map.entry('定', "정"),
            Map.entry('時', "시"), Map.entry('日', "일"), Map.entry('月', "월"), Map.entry('年', "년"), Map.entry('人', "인"), Map.entry('者', "자"),
            Map.entry('的', "적"), Map.entry('中', "중"), Map.entry('內', "내"), Map.entry('内', "내"), Map.entry('外', "외"), Map.entry('上', "상"),
            Map.entry('下', "하"), Map.entry('大', "대"), Map.entry('小', "소"), Map.entry('新', "신"), Map.entry('前', "전"), Map.entry('後', "후"),
            Map.entry('用', "용"), Map.entry('事', "사"), Map.entry('等', "등"), Map.entry('別', "별"), Map.entry('度', "도"), Map.entry('量', "량"),
            Map.entry('數', "수"), Map.entry('費', "비"), Map.entry('額', "액"));

    /** 한글 사이나 곁에 낀 한자 한 글자: 앞뒤가 한자가 아니다 */
    private static final Pattern SLIP = Pattern.compile("(?<![\\p{IsHan}])(\\p{IsHan})(?![\\p{IsHan}])");

    /** 한자가 든 글에서 표에 있는 한글 낱말 속 한자 한 글자를 한글로 바꾼다. 한자가 없으면 그대로 */
    static String fixed(String text) {
        if (text == null || text.isEmpty() || !HAN.matcher(text).find()) return text;
        Matcher m = SLIP.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            char c = m.group(1).charAt(0);
            String hangul = TABLE.get(c);
            boolean nextToHangul = (m.start() > 0 && isHangul(text.charAt(m.start() - 1))) || (m.end() < text.length() && isHangul(text.charAt(m.end())));
            m.appendReplacement(sb, Matcher.quoteReplacement(hangul != null && nextToHangul ? hangul : m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");

    private static boolean isHangul(char c) {
        return c >= '가' && c <= '힣';
    }

    /** 단계 결과를 JSON 으로 바꿔 한자를 고친 뒤 되돌린다. 한자가 없거나 되돌리지 못하면 원래 값 */
    static <T> T fixedValue(T value, Class<T> type) {
        if (value == null) return null;
        if (value instanceof String s) {
            @SuppressWarnings("unchecked") T out = (T) fixed(s);
            return out;
        }
        try {
            String json = StageCallService.json(value);
            String fixed = fixed(json);
            if (fixed.equals(json)) return value;
            return JSON.readValue(fixed, type);
        } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException e) {
            return value;
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
}
