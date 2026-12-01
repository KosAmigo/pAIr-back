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

    @Test
    @DisplayName("문서 이름의 부서가 작성 부서다: 인물 목록 부서도 문서 이름에서 만들고, 다시 만들어도 같다")
    void deptFromDocName() {
        var docs = List.of(new String[] {"자료/배차팀 순회 업무 보고.pdf", "배차 기록"}, new String[] {"자료/자료협력실 야간 담당자 메일.pdf", ""},
                new String[] {"자료/공연협력실 음원사용 공문.pdf", ""}, new String[] {"자료/주간 정산 회의록.pdf", "회의 기록"});
        var cast = CompanyRosterService.cast("한빛상사", docs);
        assertThat(cast.depts()).containsExactly("배차팀", "자료협력실", "공연협력실");
        assertThat(CompanyRosterService.roster(cast)).isEqualTo(CompanyRosterService.roster(CompanyRosterService.cast("한빛상사", docs)));
        assertThat(CompanyRosterService.roster(cast).stream().map(CompanyRosterService.Person::dept)).contains("배차팀", "자료협력실", "공연협력실");
        for (var d : docs.subList(0, 3)) {
            String want = CompanyRosterService.deptsIn(d[0]).getFirst();
            var pages = List.of("작성자: 모르는사람 대리\n작성 부서: 영업팀\n\n## 1. 내용\n- 확인");
            var meta = PdfMarkdownService.parse(DocKindService.withHead("보고서", d[0], pages, cast)).meta();
            assertThat(meta.get("작성 부서")).isEqualTo(want);
            assertThat(CompanyRosterService.find(cast, meta.get("작성자")).dept()).isEqualTo(want);
            var mail = PdfMarkdownService.parse(DocKindService.withHead("메일", d[0], List.of("보낸 사람: 영업팀 박 대리\n\n안녕하세요."), cast)).meta();
            assertThat(mail.get("보낸 사람")).startsWith(want + " ");
        }
        // 이름에 부서가 없으면 기본 부서가 섞여도 목록 안의 사람이 쓴다
        assertThat(CompanyRosterService.authorOf(cast, docs.get(3)[0]).role()).isEqualTo("MEMBER");
    }

    @Test
    @DisplayName("부서 이름 찾기: 회의실·결과 같은 말은 부서가 아니다")
    void deptWords() {
        assertThat(CompanyRosterService.deptsIn("배차팀 회의실 결과 보고")).containsExactly("배차팀");
        assertThat(CompanyRosterService.deptsIn("자료협력실·구매팀 협의")).containsExactly("자료협력실", "구매팀");
    }
}
