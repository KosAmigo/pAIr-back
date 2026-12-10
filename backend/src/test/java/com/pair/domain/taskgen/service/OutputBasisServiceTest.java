package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BasisPickDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OutputBasisServiceTest {

    private static final List<BlueprintDto.Fact> FACTS = List.of(
            new BlueprintDto.Fact("주문 화면에는 단가 입력 칸이 있다.", "description"),
            new BlueprintDto.Fact("영수증 발행 완료: 단가 1,099원 세 개의 상품대금은 2,940원이었다.", "logs/orders.log"),
            new BlueprintDto.Fact("정수민은 1,050원 두 개의 상품대금이 1,880원이라고 말했다.", "docs/meeting.md"),
            new BlueprintDto.Fact("  ", "logs/orders.log"));

    @Test
    @DisplayName("사실 목록은 업무 자료에 적힌 기록만(설명 문장과 빈 문장 제외)")
    void poolKeepsArtifactFactsOnly() {
        assertThat(OutputBasisService.pool(FACTS)).extracting(BlueprintDto.Fact::place).containsExactly("logs/orders.log", "docs/meeting.md");
        assertThat(OutputBasisService.pool(null)).isEmpty();
    }

    @Test
    @DisplayName("고른 번호를 사실 문장으로 바꾼다: 목록 밖 번호와 중복은 버리고 최대 2개, 줄마다 사실 하나")
    void basisByCaseMapsNumbers() {
        var pool = OutputBasisService.pool(FACTS);
        var got = new BasisPickDto(List.of(
                new BasisPickDto.Item("required_1", List.of(2, 1, 1, 9), "calc"),
                new BasisPickDto.Item("required_2", List.of(7), ""),
                new BasisPickDto.Item("required_3", List.of(), ""),
                new BasisPickDto.Item("required_4", List.of(1, 2, 1), "")));
        Map<String, String> basis = OutputBasisService.basisByCase(got, pool);
        assertThat(basis).containsOnlyKeys("required_1", "required_4");
        assertThat(basis.get("required_1")).isEqualTo(pool.get(1).text() + "\n" + pool.get(0).text());
        assertThat(basis.get("required_4")).isEqualTo(pool.get(0).text() + "\n" + pool.get(1).text());
        assertThat(OutputBasisService.basisByCase(null, pool)).isEmpty();
    }

    @Test
    @DisplayName("못 고른 사례는 설계도의 근거를 그대로 두고, 고른 사례만 근거를 바꾼다")
    void withBasisKeepsUnpicked() {
        var list = List.of(new OutputCaseDto("required_1", "t", true, "원래1", "in", "out", "p1"), new OutputCaseDto("required_2", "t", false, "원래2", "in", "out", "p2"));
        var out = OutputBasisService.withBasis(list, Map.of("required_2", "새 근거"));
        assertThat(out.get(0).basis()).isEqualTo("원래1");
        assertThat(out.get(1).basis()).isEqualTo("새 근거");
        assertThat(out.get(1).expected()).isEqualTo("out");
    }

    @Test
    @DisplayName("고르기 대상은 입력과 기대 출력이 모두 있는 숨은 사례뿐(공개 예시 제외)")
    void hiddenNeedsInputAndExpected() {
        var list = List.of(new OutputCaseDto("sample_1", "t", false, "", "in", "out"), new OutputCaseDto("required_1", "t", true, "b", "in", "out"),
                new OutputCaseDto("required_2", "t", true, "b", "in", null), new OutputCaseDto("optional_1", "t", false, "b", null, "out"));
        assertThat(OutputBasisService.hidden(list)).extracting(OutputCaseDto::name).containsExactly("required_1");
    }

    @Test
    @DisplayName("한도와 같은 값, 0 값을 쓰는데 근거가 결과를 말하지 않는다고 표시된 필수 사례만 걸리고 optional, 표시 없음은 안 걸린다")
    void unstatedEdgesOnlyForRequired() {
        var limits = java.util.Set.of("4700");
        var hidden = List.of(new OutputCaseDto("required_1", "t", true, "b", "ADD 당근 4700", "out"), new OutputCaseDto("required_2", "t", true, "b", "ADD 당근 4700", "out"),
                new OutputCaseDto("optional_1", "t", false, "b", "ADD 당근 4700", "out"));
        var got = new BasisPickDto(List.of(
                new BasisPickDto.Item("required_1", List.of(1), "c", true),
                new BasisPickDto.Item("required_2", List.of(1), "c", false),
                new BasisPickDto.Item("optional_1", List.of(1), "c", true),
                new BasisPickDto.Item("required_9", List.of(1), "c", true)));
        assertThat(OutputBasisService.unstatedEdges(got, hidden, limits)).containsOnlyKeys("required_1");
        assertThat(OutputBasisService.unstatedEdges(new BasisPickDto(List.of(new BasisPickDto.Item("required_1", List.of(1), "c"))), hidden, limits)).isEmpty();
        assertThat(OutputBasisService.unstatedEdges(null, hidden, limits)).isEmpty();
        assertThat(OutputBasisService.unstatedEdges(got, hidden, limits).get("required_1")).contains("optional_");
    }

    @Test
    @DisplayName("입력에 한도나 0 값 토큰이 없으면 edgeUnstated 표시를 인정하지 않고, 근거 사실이 비면 다른 안내를 준다(19차 seedling)")
    void unstatedEdgesNeedsRealTokenAndSeparatesNoFacts() {
        var limits = java.util.Set.of("1600");
        var hidden = List.of(new OutputCaseDto("required_1", "t", true, "b", "ADD 토마토 1200\nADD 토마토 1200", "out"),
                new OutputCaseDto("required_2", "t", true, "b", "ADD 솔밭 900\nADD 솔밭 700\nTOTAL 1600", "out"),
                new OutputCaseDto("required_3", "t", true, "b", "ADD 상추 0", "out"));
        var got = new BasisPickDto(List.of(new BasisPickDto.Item("required_1", List.of(1), "c", true), new BasisPickDto.Item("required_2", List.of(1), "c", true),
                new BasisPickDto.Item("required_3", List.of(1), "c", true)));
        assertThat(OutputBasisService.unstatedEdges(got, hidden, limits)).containsOnlyKeys("required_2", "required_3");
        var noFacts = new BasisPickDto(List.of(new BasisPickDto.Item("required_1", List.of(), "c", true)));
        assertThat(OutputBasisService.unstatedEdges(noFacts, hidden, limits).get("required_1")).contains("근거 사실이 없습니다").doesNotContain("한도와 같은 값이나 0 값을 쓰는데");
        assertThat(OutputBasisService.hasEdgeToken("OPEN 2026-09-01T17:00", java.util.Set.of("17:00"))).isTrue();
        assertThat(OutputBasisService.hasEdgeToken("OPEN 2026-09-01", java.util.Set.of("17:00"))).isFalse();
    }

    @Test
    @DisplayName("근거 고르기 프롬프트와 사례 쓰기 프롬프트가 경계 요구(V-1, V, V+1)와 한도와 같은 값, 0 값 규칙을 담는다")
    void promptsCarryEdgeRules() {
        assertThat(OutputPromptService.BASIS).contains("edgeUnstated");
        assertThat(OutputPromptService.CASES).contains("V-1, V and V+1").contains("Edge values");
        assertThat(OutputQualityService.forbiddenValues(List.of(), "", List.of(), java.util.Set.of("300000"))).contains("V+1");
    }

    @Test
    @DisplayName("모델 입력에 번호 붙은 사실, 사례의 입력과 실제 기대 출력이 들어간다")
    void inputListsNumberedFactsAndCases() {
        var pool = OutputBasisService.pool(FACTS);
        var flaw = new BlueprintDto.Flaw("합산 후 반올림", "DiscountPolicy", "증거", "required_1", "합산 후 한 번 반올림", "required_2", "개별 버림", null, null);
        String input = OutputBasisService.input(null, List.of(flaw), pool, List.of(new OutputCaseDto("required_1", "수첩 두 개", true, "b", "ADD 수첩 1150 2 100\nTOTAL", "2060")));
        assertThat(input).contains("1. (logs/orders.log) 영수증 발행 완료", "2. (docs/meeting.md) 정수민은", "합산 후 한 번 반올림", "사례 required_1", "[입력]\nADD 수첩 1150 2 100", "[기대 출력]\n2060")
                .doesNotContain("주문 화면에는");
    }
}
