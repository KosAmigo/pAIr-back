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

    /** 15차 culture-instructor-month-end 관련 적은 문서와 같은 꼴: 모델이 쓴 표 16줄(머리줄 포함)에 코드 표 5줄이 붙어 21줄이 된다 */
    private static String reportWithRows(int dataRows) {
        StringBuilder sb = new StringBuilder("## 1. 요약\n회차별 출연비를 점검함.\n\n## 2. 현황\n\n| 회차 | 출연자 | 금액 |\n|---|---|---|");
        for (int i = 1; i <= dataRows; i++) sb.append("\n| ").append(i).append("회차 | 출연자").append(i).append(" | ").append(10000 + i * 500).append(" |");
        sb.append("\n\n## 3. 검토·분석\n출연비 항목을 대조함.\n\n## 4. 건의\n다음 점검을 진행함.");
        return sb.toString();
    }

    @Test
    @DisplayName("코드 기록 표 때문에 표 줄이 20줄을 넘어도 모양 검사는 실패하지 않고, 모델이 쓴 표가 넘으면 여전히 실패한다")
    void shapeCheckIgnoresRecordTableRows() {
        List<String> ok = BizRecordTableService.appended(PATH, List.of(reportWithRows(15)));
        assertThat(ok.getFirst().lines().filter(l -> l.startsWith("|") && !l.contains("---")).count()).isEqualTo(21);
        var docs = List.of(new BizDraftDto.DocDraft(PATH, ok));
        assertThat(BizCheckService.shapeCheck(docs, p -> "보고서").ok()).isTrue();
        List<String> over = BizRecordTableService.appended(PATH, List.of(reportWithRows(21)));
        var bad = BizCheckService.shapeCheck(List.of(new BizDraftDto.DocDraft(PATH, over)), p -> "보고서");
        assertThat(bad.ok()).isFalse();
        assertThat(bad.detail()).contains("표 줄이 22개");
    }

    @Test
    @DisplayName("기록 표를 뺀 쪽 글에는 표 머리와 건수 줄이 없고, 표가 없으면 그대로다")
    void strippedPagesDropsTable() {
        List<String> with = BizRecordTableService.appended(PATH, List.of("본문 줄이다."));
        assertThat(BizRecordTableService.strippedPages(with)).containsExactly("본문 줄이다.");
        List<String> none = List.of("본문 줄이다.");
        assertThat(BizRecordTableService.strippedPages(none)).isSameAs(none);
    }

    @Test
    @DisplayName("만들어지지 않은 관련 적은 파일 경로를 찾는다")
    void missingFillerPaths() {
        var bp = TaskPipelineServiceTest.bizBlueprint();
        var have = new com.pair.domain.taskgen.dto.FillerDto(List.of());
        assertThat(FillerService.missingPaths(have, bp)).containsExactlyInAnyOrderElementsOf(bp.fillers().stream().map(f -> f.path()).toList());
        var all = new com.pair.domain.taskgen.dto.FillerDto(bp.fillers().stream().map(f -> new com.pair.domain.taskgen.dto.DevDraftDto.FileDraft(f.path(), "글")).toList());
        assertThat(FillerService.missingPaths(all, bp)).isEmpty();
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
