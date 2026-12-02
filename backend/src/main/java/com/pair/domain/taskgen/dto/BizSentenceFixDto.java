package com.pair.domain.taskgen.dto;

import java.util.List;

/** BIZ 문서의 걸린 문장만 고쳐 쓴 결과: 원래 문장(before)과 고친 문장(after) 쌍 */
public record BizSentenceFixDto(List<Fix> fixes) {

    public record Fix(String before, String after) {}
}
