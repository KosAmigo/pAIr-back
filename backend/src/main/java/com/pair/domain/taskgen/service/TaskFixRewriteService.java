package com.pair.domain.taskgen.service;

/**
 * 문서 하나(또는 짧은 글 하나)를 지적에 맞게 다시 쓰는 호출. 운영 구현은 TaskFixModelRewriteService 이고, 시험에서는 가짜로 바꾼다.
 * text 는 쪽을 PAGE_MARK 줄로 이은 글이고, 돌려주는 글도 같은 모양이다
 */
@FunctionalInterface
public interface TaskFixRewriteService {

    /** 쪽 사이를 가르는 줄 */
    String PAGE_MARK = "<<<쪽>>>";

    /** costUsd: 이 호출의 비용(달러) */
    record Rewritten(String text, double costUsd) {}

    /** instruction: 고칠 지적들(번호 붙인 글), text: 지금 글 */
    Rewritten rewrite(String instruction, String text);
}
