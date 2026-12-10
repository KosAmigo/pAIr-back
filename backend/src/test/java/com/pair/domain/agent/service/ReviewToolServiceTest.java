package com.pair.domain.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.agent.exception.AgentToolException;

class ReviewToolServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();

    static final String CSV = """
            날짜,지점,매출
            2026-01-03,강남,"1,200"
            2026-01-04,강남,800
            2026-01-04,홍대,500원
            2026-01-05,홍대,메모
            """;

    ReviewMaterialDto material() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("task/description.md", "강남 지점의 1월 매출은 2,000원이다.\n홍대 지점은 쉬는 날이 있다.");
        files.put("data/sales.csv", CSV);
        files.put("docs/report.pdf", "--- 1쪽 ---\n강남  지점 1월 매출 합계는 2,100원입니다.\n--- 2쪽 ---\n끝");
        return new ReviewMaterialDto(files);
    }

    String call(String tool, String args) {
        AgentToolDto t = ReviewToolService.tools(material()).stream().filter(x -> x.name().equals(tool)).findFirst().orElseThrow();
        try {
            return t.handler().apply(JSON.readTree(args));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("list_files 는 경로, 크기, CSV 머리글을 경로 순으로 보여 준다")
    void listFiles() {
        String out = call("list_files", "{}");
        assertThat(out).contains("data/sales.csv (").contains("header: 날짜,지점,매출").contains("task/description.md");
        assertThat(out.indexOf("data/sales.csv")).isLessThan(out.indexOf("task/description.md"));
    }

    @Test
    @DisplayName("read_file 은 줄 번호를 붙이고 줄 범위를 지킨다, 없는 파일은 안내 오류")
    void readFile() {
        assertThat(call("read_file", "{\"path\":\"data/sales.csv\",\"fromLine\":2,\"toLine\":3}")).contains("2| 2026-01-03,강남").contains("3| 2026-01-04,강남").doesNotContain("4| ");
        assertThatThrownBy(() -> call("read_file", "{\"path\":\"nope.csv\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("list_files");
    }

    @Test
    @DisplayName("search_text 는 대소문자와 공백을 무시하고 모든 파일에서 경로:줄로 찾는다")
    void searchText() {
        String out = call("search_text", "{\"query\":\"강남 지점 1월  매출\"}");
        assertThat(out).contains("docs/report.pdf:2|").doesNotContain("sales.csv").doesNotContain("task/description.md");
        assertThat(call("search_text", "{\"query\":\"1월 매출\"}")).contains("task/description.md:1|").contains("docs/report.pdf:2|");
        assertThat(call("search_text", "{\"query\":\"강남\",\"path\":\"data/sales.csv\"}")).contains("data/sales.csv:2|").contains("data/sales.csv:3|");
        assertThat(call("search_text", "{\"query\":\"없는말\"}")).isEqualTo("(no matches)");
        assertThat(call("search_text", "{\"query\":\"합계는 [0-9,]+원\",\"regex\":true}")).contains("docs/report.pdf:2|");
        assertThatThrownBy(() -> call("search_text", "{\"query\":\"(\",\"regex\":true}")).isInstanceOf(AgentToolException.class);
    }

    @Test
    @DisplayName("csv_query: 필터, 개수, 합계(쉼표와 단위 무시), 최대, 서로 다른 값, 묶음")
    void csvQuery() {
        assertThat(call("csv_query", "{\"path\":\"data/sales.csv\",\"filters\":[{\"column\":\"지점\",\"op\":\"=\",\"value\":\"강남\"}],\"aggregate\":\"sum\",\"column\":\"매출\"}"))
                .contains("matched 2 of 4 rows").contains("sum(매출) = 2000 over 2 numbers");
        assertThat(call("csv_query", "{\"path\":\"data/sales.csv\",\"aggregate\":\"sum\",\"column\":\"매출\"}")).contains("= 2500 over 3 numbers (1 non-numeric cells skipped)");
        assertThat(call("csv_query", "{\"path\":\"data/sales.csv\",\"filters\":[{\"column\":\"매출\",\"op\":\">=\",\"value\":\"800\"}],\"aggregate\":\"count\"}")).contains("count=2");
        assertThat(call("csv_query", "{\"path\":\"data/sales.csv\",\"aggregate\":\"max\",\"column\":\"매출\"}")).contains("max(매출) = 1200");
        assertThat(call("csv_query", "{\"path\":\"data/sales.csv\",\"aggregate\":\"distinct\",\"column\":\"지점\"}")).contains("2 values: 강남 | 홍대");
        assertThat(call("csv_query", "{\"path\":\"data/sales.csv\",\"aggregate\":\"sum\",\"column\":\"매출\",\"groupBy\":\"지점\"}")).contains("지점=강남: sum(매출) = 2000").contains("지점=홍대: sum(매출) = 500");
        assertThat(call("csv_query", "{\"path\":\"data/sales.csv\",\"filters\":[{\"column\":\"날짜\",\"op\":\"contains\",\"value\":\"01-04\"}]}")).contains("3| 2026-01-04,강남,800").contains("4| 2026-01-04,홍대,500원");
    }

    @Test
    @DisplayName("csv_query 오류는 고칠 수 있게 안내한다: 없는 열, 열이 필요한 계산")
    void csvQueryErrors() {
        assertThatThrownBy(() -> call("csv_query", "{\"path\":\"data/sales.csv\",\"aggregate\":\"sum\",\"column\":\"금액\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("Columns: 날짜, 지점, 매출");
        assertThatThrownBy(() -> call("csv_query", "{\"path\":\"data/sales.csv\",\"aggregate\":\"sum\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("needs the column");
    }

    @Test
    @DisplayName("도구는 읽기 전용이다: 이름이 읽기 동작뿐이고 글 모음은 바뀌지 않는다")
    void readOnly() {
        ReviewMaterialDto m = material();
        assertThat(ReviewToolService.tools(m)).extracting(AgentToolDto::name).containsExactly("list_files", "read_file", "search_text", "csv_query", "calc");
        assertThatThrownBy(() -> m.files().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }
}
