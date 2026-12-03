package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.dto.DeliverableDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.service.DeliverableService.Kind;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DeliverableServiceTest {

    private static BlueprintDto bp(String title, String scenario, String question, List<BlueprintDto.Doc> docs) {
        return new BlueprintDto(title, "요약", "sample-task", "분석", List.of(), scenario, List.of(), List.of(), List.of(), List.of(),
                List.of(new BlueprintDto.Judgment(question, "근거", List.of(new BlueprintDto.Option("가안", "사실1"), new BlueprintDto.Option("나안", "사실2")))),
                List.of(), null, List.of(), List.of(), docs, List.of(), List.of());
    }

    private static BlueprintDto mailBp() {
        return bp("환불 문의 회신", "고객이 환불 가능 여부를 문의했고 회신해야 한다", "어느 기준으로 답할지",
                List.of(new BlueprintDto.Doc("자료/고객 문의 메일.pdf", "고객 문의"), new BlueprintDto.Doc("자료/환불 규정.pdf", "규정")));
    }

    @Test
    @DisplayName("시나리오와 판단 지점의 말로 후보를 3개 이하로 좁히고 점수 높은 형태가 앞에 온다")
    void candidatesNarrow() {
        List<Kind> c = DeliverableService.candidates(mailBp());
        assertThat(c).hasSizeBetween(2, DeliverableService.MAX_CANDIDATES);
        assertThat(c.getFirst()).isEqualTo(Kind.MAIL_REPLY);
    }

    @Test
    @DisplayName("말이 하나도 맞지 않아도 후보는 2개 이상이다")
    void candidatesPad() {
        List<Kind> c = DeliverableService.candidates(bp("제목", "상황", "질문", List.of()));
        assertThat(c).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("같은 후보가 반복되면 최근에 덜 쓴 형태를 고른다")
    void pickPrefersLessUsed() {
        List<Kind> cands = List.of(Kind.MAIL_REPLY, Kind.DECISION_MEMO, Kind.CALC_SHEET);
        assertThat(DeliverableService.pick(cands, List.of())).isEqualTo(Kind.MAIL_REPLY);
        assertThat(DeliverableService.pick(cands, List.of(Kind.MAIL_REPLY))).isEqualTo(Kind.DECISION_MEMO);
        assertThat(DeliverableService.pick(cands, List.of(Kind.MAIL_REPLY, Kind.DECISION_MEMO, Kind.MAIL_REPLY))).isEqualTo(Kind.CALC_SHEET);
    }

    @Test
    @DisplayName("같은 설계도를 연달아 만들어도 한 배치 안에서 형태가 섞인다")
    void chooseMixesInBatch() {
        DeliverableService service = new DeliverableService();
        Map<Kind, Integer> seen = new EnumMap<>(Kind.class);
        List<String> kinds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            DeliverableDto d = service.choose(mailBp());
            kinds.add(d.kind());
            seen.merge(DeliverableService.kindOf(d), 1, Integer::sum);
        }
        assertThat(seen.size()).isGreaterThanOrEqualTo(2);
        assertThat(seen.values()).allSatisfy(n -> assertThat(n).isLessThanOrEqualTo(3));
        assertThat(kinds).hasSize(6);
    }

    @Test
    @DisplayName("형태마다 파일 이름과 필수 제목이 다르다")
    void filesAndHeadings() {
        assertThat(Kind.MAIL_REPLY.file()).isEqualTo("회신 메일.md");
        assertThat(Kind.DECISION_MEMO.file()).isEqualTo("의사결정 메모.md");
        assertThat(Kind.ONE_PAGE_REPORT.file()).isEqualTo("1장 보고서.md");
        assertThat(Kind.CALC_SHEET.file()).isEqualTo("계산표.md");
        assertThat(Kind.PLAN.file()).isEqualTo("기획안.md");
        assertThat(Kind.MAIL_REPLY.headings()).containsExactly("## 본문");
        assertThat(Kind.DECISION_MEMO.headings()).containsExactly("## 결정할 것", "## 선택지 비교", "## 추천과 이유", "## 더 확인할 것");
        assertThat(Kind.ONE_PAGE_REPORT.headings()).containsExactly("## 요약", "## 현황 수치", "## 건의");
        assertThat(Kind.CALC_SHEET.headings()).containsExactly("## 계산표", "## 계산 근거");
        assertThat(Kind.PLAN.headings()).containsExactly("## 결론", "## 근거", "## 리스크");
    }

    @Test
    @DisplayName("틀의 필수 제목은 모두 들어 있고 아직 내용은 비어 있다")
    void templatesHaveHeadings() {
        for (Kind k : Kind.values()) {
            DeliverableDto d = DeliverableService.of(k, mailBp());
            String text = DeliverableService.template(d, "과제 제목");
            assertThat(k.headings()).allSatisfy(h -> assertThat(text).contains(h));
        }
        String plan = DeliverableService.template(DeliverableDto.plan(), "과제 제목");
        assertThat(plan).isEqualTo("# 과제 제목\n\n## 결론\n\n## 근거\n\n## 리스크\n");
    }

    @Test
    @DisplayName("회신 메일: 받는 사람은 요청 메일을 보낸 사람, 제목은 Re: 과제 제목, 틀 머리에 코드가 채운다")
    void mailHeaderFilled() {
        DeliverableDto d = DeliverableService.of(Kind.MAIL_REPLY, mailBp());
        assertThat(d.kind()).isEqualTo("MAIL_REPLY");
        assertThat(d.file()).isEqualTo("회신 메일.md");
        assertThat(d.mail().to()).isNotBlank().contains("팀");
        assertThat(d.mail().subject()).isEqualTo("Re: 환불 문의 회신");
        String text = DeliverableService.template(d, "환불 문의 회신");
        assertThat(text).startsWith("받는 사람: " + d.mail().to()).contains("참조: ").contains("제목: Re: 환불 문의 회신").endsWith("## 본문\n");
        assertThat(DeliverableService.of(Kind.DECISION_MEMO, mailBp()).mail()).isNull();
    }

    @Test
    @DisplayName("형태별 체크리스트 항목과 프롬프트 안내가 형태마다 다르다")
    void checklistItemsPerKind() {
        assertThat(Kind.MAIL_REPLY.items()).anyMatch(s -> s.contains("본문 첫 문단")).anyMatch(s -> s.contains("요청한 것"));
        assertThat(Kind.DECISION_MEMO.items()).anyMatch(s -> s.contains("선택지마다 장점과 단점")).anyMatch(s -> s.contains("추천과 이유"));
        assertThat(Kind.ONE_PAGE_REPORT.items()).anyMatch(s -> s.contains("3줄"));
        assertThat(Kind.CALC_SHEET.items()).anyMatch(s -> s.contains("계산식"));
        String memo = DeliverableService.promptBlock(DeliverableService.of(Kind.DECISION_MEMO, mailBp()));
        assertThat(memo).contains("의사결정 메모.md").contains("1. 결정할 것을 한 문장으로 쓴다");
        assertThat(memo).isNotEqualTo(DeliverableService.promptBlock(DeliverableDto.plan()));
    }

    @Test
    @DisplayName("deliverable 이 없거나 모르는 값이면 기획안으로 본다")
    void unknownIsPlan() {
        assertThat(DeliverableService.kindOf(null)).isEqualTo(Kind.PLAN);
        assertThat(DeliverableService.kindOf(new DeliverableDto("???", "x.md", null))).isEqualTo(Kind.PLAN);
        assertThat(DeliverableDto.planOf(null).file()).isEqualTo("기획안.md");
        assertThat(DeliverableDto.planOf("기획안.md").kind()).isEqualTo("PLAN");
    }
}
