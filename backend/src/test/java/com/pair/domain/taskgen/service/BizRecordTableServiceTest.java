package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 코드가 문서 끝에 붙이는 중립 숫자 기록 표 */
class BizRecordTableServiceTest {

    private static final String PATH = "자료/운영 메모.pdf";

    @Test
    @DisplayName("마지막 쪽 끝에 기록 표가 한 번만 붙고, 같은 경로면 숫자도 같다")
    void appendedOnceAndStable() {
        List<String> pages = List.of("## 1. 개요\n본문 한 줄.", "## 2. 경과\n다음 줄.");
        List<String> once = BizRecordTableService.appended(PATH, pages);
        assertThat(once.getFirst()).isEqualTo(pages.getFirst());
        assertThat(once.getLast()).startsWith(pages.getLast()).contains(BizRecordTableService.MARK).contains("| 구분 | 접수 | 처리 | 보류 |");
        assertThat(BizRecordTableService.appended(PATH, once)).isEqualTo(once); // 이미 있으면 그대로
        assertThat(BizRecordTableService.appended(PATH, pages)).isEqualTo(once);
        assertThat(BizRecordTableService.appended("자료/다른 문서.pdf", pages)).isNotEqualTo(once); // 경로마다 다른 숫자
    }

    @Test
    @DisplayName("표는 머리줄 뺀 4행이고 처리와 보류 건수의 합이 접수 건수다")
    void rowsAddUp() {
        String table = BizRecordTableService.appended(PATH, List.of("본문")).getFirst();
        var rows = table.lines().filter(l -> l.startsWith("| ") && !l.contains("구분 |")).toList();
        assertThat(rows).hasSize(BizRecordTableService.ROWS);
        for (String r : rows) {
            String[] c = r.replaceAll("^\\| | \\|$", "").split(" \\| ");
            assertThat(Integer.parseInt(c[2]) + Integer.parseInt(c[3])).isEqualTo(Integer.parseInt(c[1]));
        }
    }

    @Test
    @DisplayName("붙은 표는 숫자표 일치 검사에서 건너뛰고, 표 밖의 낯선 숫자는 여전히 잡는다")
    void documentsCheckSkipsRecordTable() {
        BlueprintDto bp = TaskPipelineServiceTest.bizBlueprint();
        List<String> clean = BizRecordTableService.appended(PATH, List.of("본문 줄이다."));
        assertThat(BizNumbersService.documentsCheck(bp, List.of(new BizDraftDto.DocDraft(PATH, clean))).ok()).isTrue();
        List<String> bad = BizRecordTableService.appended(PATH, List.of("이번 건은 987654건이다."));
        assertThat(BizNumbersService.documentsCheck(bp, List.of(new BizDraftDto.DocDraft(PATH, bad))).ok()).isFalse();
    }

    @Test
    @DisplayName("기록 표가 붙으면 숫자 밀도가 오른다(필요한 문서와 관련 적은 문서에 같은 틀)")
    void tableRaisesDensity() {
        String body = "가".repeat(900);
        var plain = new BizDraftDto.DocDraft(PATH, List.of(body));
        var withTable = new BizDraftDto.DocDraft(PATH, BizRecordTableService.appended(PATH, List.of(body)));
        assertThat(BizDensityService.density(withTable)).isGreaterThan(BizDensityService.density(plain));
    }
}
