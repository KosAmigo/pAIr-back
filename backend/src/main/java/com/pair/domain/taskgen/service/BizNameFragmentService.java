package com.pair.domain.taskgen.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 이름 조각 고치기: "서 대리, 직전 분기 …"처럼 한 글자 + 직급 + 쉼표로 시작하는 말.
 * 이름을 회사 인물 목록으로 바꾸는 과정에서 이름이 잘려 남은 것이다(18차 stationery 회의록 "서 대리,", "정 주임,", "이 주임,").
 * 조각에 맞는 목록 사람이 한 명이면 그 사람 이름으로 되살리고, 아니면 호칭을 지운다. 모델을 부르지 않는다
 */
final class BizNameFragmentService {

    private BizNameFragmentService() {}

    private static final String RANKS = "사원|주임|대리|과장|차장|부장|팀장|이사";
    /** 한 글자 이름 조각 + 직급 + 쉼표("서 대리,"). 앞이 한글이면 온전한 이름의 끝이므로 조각이 아니다 */
    private static final Pattern FRAGMENT = Pattern.compile("(?<![가-힣])([가-힣])\\s?(" + RANKS + ")\\s*[,，]\\s*");

    /** 글 속 이름 조각 호칭("서 대리,")들 */
    static List<String> hits(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = FRAGMENT.matcher(text == null ? "" : text);
        while (m.find()) out.add(m.group().strip());
        return out;
    }

    /** 쪽 글마다 이름 조각을 고친다. 바뀐 것이 없으면 같은 목록 */
    static List<String> fixed(List<String> pages, CompanyRosterService.Cast cast) {
        if (pages == null) return null;
        List<CompanyRosterService.Person> roster = CompanyRosterService.roster(cast);
        List<String> out = new ArrayList<>();
        for (String page : pages) out.add(page == null ? null : fixedText(page, roster));
        return out.equals(pages) ? pages : out;
    }

    static String fixedText(String text, List<CompanyRosterService.Person> roster) {
        Matcher m = FRAGMENT.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            char piece = m.group(1).charAt(0);
            String rank = m.group(2);
            List<CompanyRosterService.Person> match = roster.stream()
                    .filter(p -> p.rank().equals(rank) && p.name().length() >= 2 && (p.name().charAt(0) == piece || p.name().charAt(1) == piece)).toList();
            String repl = match.size() == 1 ? match.getFirst().name() + " " + rank + ", " : "";
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
