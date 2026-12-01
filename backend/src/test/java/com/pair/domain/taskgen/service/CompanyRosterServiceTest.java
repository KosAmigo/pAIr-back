package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CompanyRosterServiceTest {

    @Test
    @DisplayName("회사 이름이 같으면 인물 목록이 같고, 7~8명에 이름이 겹치지 않는다")
    void rosterIsStable() {
        var a = CompanyRosterService.roster("한빛상사");
        assertThat(a).isEqualTo(CompanyRosterService.roster("한빛상사")).hasSizeBetween(7, 8);
        assertThat(a.stream().map(CompanyRosterService.Person::name).distinct()).hasSameSizeAs(a);
        assertThat(a.stream().filter(p -> p.role().equals("EXEC"))).hasSize(1);
    }

    @Test
    @DisplayName("머리 정보: 작성자·부서·참석자가 목록 사람으로 맞춰진다")
    void headUsesRoster() {
        var pages = List.of("작성일: 2026-04-12\n작성 부서: 마케팅팀\n작성자: 모르는사람 대리\n일시: 2026-04-12 14:00\n참석자: 외부인 영업팀\n\n## 1. 안건\n- 확인");
        var meta = PdfMarkdownService.parse(DocKindService.withHead("회의록", "자료/회의.pdf", pages, "한빛상사")).meta();
        var author = CompanyRosterService.find("한빛상사", meta.get("작성자"));
        assertThat(author).isNotNull();
        assertThat(meta.get("작성 부서")).isEqualTo(author.dept());
        assertThat(meta.get("참석자")).contains(author.name());
        assertThat(meta.get("참석자")).doesNotContain("외부인");
    }

    @Test
    @DisplayName("결재: 담당은 작성일, 팀장·임원은 그 뒤 날짜이고 비거나 전결인 칸이 있다")
    void approvalDates() {
        boolean blank = false, delegated = false;
        for (int i = 0; i < 40; i++) {
            Map<String, String> meta = new LinkedHashMap<>();
            meta.put("회사명", "한빛상사");
            meta.put("작성일", "2026-06-03");
            meta.put("문서번호", "총무-2026-" + (1000 + i));
            meta.put("작성자", CompanyRosterService.authorOf("한빛상사", "p" + i).label());
            var st = CompanyRosterService.approval(meta);
            assertThat(st.getFirst().date()).isEqualTo("06/03");
            for (var s : st) if (s.signed()) assertThat(s.date().compareTo("06/03")).isGreaterThanOrEqualTo(0);
            blank |= st.stream().anyMatch(s -> !s.signed() && !s.delegated());
            delegated |= st.stream().anyMatch(CompanyRosterService.Stamp::delegated);
        }
        assertThat(blank).isTrue();
        assertThat(delegated).isTrue();
    }

    @Test
    @DisplayName("본문에 목록에 없는 사람이나 다른 직급·부서가 있으면 문제로 알린다")
    void problems() {
        var p = CompanyRosterService.roster("한빛상사").get(4);
        String other = p.rank().equals("과장") ? "대리" : "과장";
        assertThat(CompanyRosterService.problems("한빛상사", p.name() + " " + p.rank() + "이 확인했다.")).isEmpty();
        assertThat(CompanyRosterService.problems("한빛상사", p.name() + " " + other + "이 확인했다.")).hasSize(1);
        assertThat(CompanyRosterService.problems("한빛상사", "윤가나 대리가 확인했다.")).hasSize(1);
        assertThat(CompanyRosterService.problems("한빛상사", p.name() + " 경리팀")).hasSize(1);
    }
}
