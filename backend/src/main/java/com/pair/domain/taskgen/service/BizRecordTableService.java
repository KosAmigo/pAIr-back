package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 비개발 문서 끝에 코드가 붙이는 중립 숫자 기록 표(기준 M1, Q2). 필요한 문서와 관련 적은 문서가 숫자 밀도로 구별되지 않게 하려고,
 * 글쓰기 모델에게 "사건 줄을 늘려라, 빈 문장을 고쳐라"를 시키지 않고 코드가 같은 틀의 표를 문서마다 붙인다.
 * 숫자는 문서 경로로 정해지는 가짜 접수·처리·보류 건수라 설계도 사실이나 정답과 아무 관계가 없고, 숫자표 일치 검사는 이 표를 건너뛴다.
 * 모델을 부르지 않는다. 이미 붙은 문서에는 다시 붙이지 않는다
 */
final class BizRecordTableService {

    /** 표 첫 줄의 표시. 숫자 검사가 이 줄부터 쪽 끝까지를 건너뛴다 */
    static final String MARK = "**처리 기록(참고)**";
    /** 표 줄 수(머리줄 제외). 문서의 표 줄 상한(20줄)과 표 하나 8행 안에 든다 */
    static final int ROWS = 4;
    /** 붙는 글 길이 어림(첨부 글자). 분량 계획이 문서마다 이만큼 덜 쓰게 한다 */
    static final int CHARS = 160;

    private static final List<String> LABELS = List.of("신규 접수", "재요청", "정정 요청", "취소 요청", "이관", "확인 대기", "반려", "추가 문의");

    private BizRecordTableService() {}

    /** 문서의 쪽 글들. 마지막 쪽 끝에 기록 표를 붙인다(이미 있으면 그대로) */
    static List<String> appended(String path, List<String> pages) {
        List<String> in = nz(pages);
        if (in.isEmpty() || contains(in)) return in;
        List<String> out = new ArrayList<>(in);
        int last = out.size() - 1;
        out.set(last, out.get(last).stripTrailing() + "\n\n" + table(path));
        return out;
    }

    /** 한 쪽의 기록 표를 뺀 글(숫자표 일치 검사용) */
    static String stripped(String page) {
        if (page == null) return "";
        int at = page.indexOf(MARK);
        return at < 0 ? page : page.substring(0, at);
    }

    /**
     * 기록 표를 뺀 쪽 글들(문체, 나열, 군더더기, 표 줄 수, 쪽 모양 검사용). 코드가 붙인 표는 모델이 쓴 글이 아니므로 이 검사들이 세지 않는다.
     * 숫자 밀도 지표만 이 표를 세어 필요한 문서와 관련 적은 문서에 같은 틀의 숫자를 준다
     */
    static List<String> strippedPages(List<String> pages) {
        List<String> in = nz(pages);
        if (!contains(in)) return in;
        List<String> out = new ArrayList<>();
        for (String p : in) out.add(p == null || !p.contains(MARK) ? p : stripped(p).stripTrailing());
        return out;
    }

    /** 문서마다 기록 표를 뺀 문서들(표가 없으면 그대로) */
    static List<com.pair.domain.taskgen.dto.BizDraftDto.DocDraft> strippedDocs(List<com.pair.domain.taskgen.dto.BizDraftDto.DocDraft> docs) {
        List<com.pair.domain.taskgen.dto.BizDraftDto.DocDraft> out = new ArrayList<>();
        for (var d : nz(docs)) out.add(d == null ? null : new com.pair.domain.taskgen.dto.BizDraftDto.DocDraft(d.path(), strippedPages(d.pages())));
        return out;
    }

    static boolean contains(List<String> pages) {
        return nz(pages).stream().anyMatch(p -> p != null && p.contains(MARK));
    }

    private static String table(String path) {
        Random rnd = new Random(String.valueOf(path).hashCode());
        List<String> labels = new ArrayList<>(LABELS);
        java.util.Collections.shuffle(labels, rnd);
        StringBuilder sb = new StringBuilder(MARK).append("\n\n| 구분 | 접수 | 처리 | 보류 |\n|---|---|---|---|");
        for (int i = 0; i < ROWS; i++) {
            int received = 6 + rnd.nextInt(35);
            int done = (int) Math.round(received * (0.5 + rnd.nextDouble() * 0.4));
            sb.append("\n| ").append(labels.get(i)).append(" | ").append(received).append(" | ").append(done).append(" | ").append(received - done).append(" |");
        }
        return sb.toString();
    }
}
