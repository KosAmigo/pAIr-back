package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 관련 적은 문서: 표 줄을 코드로 줄이기, 걸린 문서만 찾아 다시 쓰기 */
class FillerTrimTest {

    private static String table(int dataRows, boolean withTotal) {
        StringBuilder sb = new StringBuilder("| 번호 | 내용 |\n|---|---|\n");
        for (int i = 1; i <= dataRows; i++) sb.append("| ").append(i).append(" | 항목 ").append(i).append(" |\n");
        if (withTotal) sb.append("| **합계** | ").append(dataRows).append(" |\n");
        return sb.toString();
    }

    private static int rows(String text) {
        return (int) text.lines().filter(l -> l.strip().startsWith("|") && !l.contains("---")).count();
    }

    @Test
    void tableOverTwentyRowsIsCutFromTheEndKeepingHeaderAndText() {
        String doc = "## 현황\n앞 글\n\n" + table(30, false) + "\n뒤 글";
        String out = FillerService.trimTables(doc);
        assertThat(rows(out)).isEqualTo(DocKindService.MAX_TABLE_ROWS);
        assertThat(out).contains("| 번호 | 내용 |").contains("| 19 | 항목 19 |").doesNotContain("| 20 | 항목 20 |").contains("앞 글").contains("뒤 글");
    }

    @Test
    void totalRowIsDroppedWithTheCutSoTheSumNeverDisagrees() {
        String out = FillerService.trimTables(table(25, true));
        assertThat(rows(out)).isLessThanOrEqualTo(DocKindService.MAX_TABLE_ROWS);
        assertThat(out).doesNotContain("합계");
    }

    @Test
    void tablesAtOrUnderTheLimitAreUntouched() {
        String small = table(18, true);
        assertThat(FillerService.trimTables(small)).isEqualTo(small);
    }

    @Test
    void cutSpreadsAcrossTablesFromTheLastOneAndKeepsTwoDataRowsEach() {
        String doc = table(12, false) + "\n사이 글\n\n" + table(12, false);
        String out = FillerService.trimTables(doc);
        assertThat(rows(out)).isEqualTo(DocKindService.MAX_TABLE_ROWS);
        assertThat(out).contains("| 12 | 항목 12 |"); // 앞 표는 그대로
    }

    @Test
    void onlyTheDocNamedByTheFailedCheckIsFlagged() {
        FillerDto filler = new FillerDto(List.of(new FileDraft("자료/회의록 A.pdf", "## 가\n내용 A 이 문장은 충분히 길게 쓴 인용 문장입니다."), new FileDraft("자료/공문 B.pdf", "## 나\n내용 B")));
        var byTitle = List.of(new GenCheckResultDto("문장 시작 (관련 적은 문서)", false, "공문 B: \"담당자는 …\"로 시작하는 문장이 4개 되풀이됩니다"));
        assertThat(FillerService.flaggedPaths(filler, byTitle)).containsExactly("자료/공문 B.pdf");
        var quoted = List.of(new GenCheckResultDto("군더더기", false, "내용 A 이 문장은 충분히 길게 쓴 인용 문장입니다. / 다른 문장"));
        assertThat(FillerService.flaggedPaths(filler, quoted)).containsExactly("자료/회의록 A.pdf");
        var prefixed = List.of(new GenCheckResultDto("군더더기", false, "문서에 사람의 동작만 서술하거나 같은 꼴로 되풀이되는 문장이 있습니다(1개): 내용 A 이 문장은 충분히 길게 쓴 인용 문장입니다."));
        assertThat(FillerService.flaggedPaths(filler, prefixed)).containsExactly("자료/회의록 A.pdf");
        var none = List.of(new GenCheckResultDto("x", false, "아무 문서도 가리키지 않음"));
        assertThat(FillerService.flaggedPaths(filler, none)).isEmpty();
    }

    @Test
    void replacedKeepsUntouchedDocsAndSwapsTheRewrittenOne() {
        BlueprintDto bp = TaskPipelineServiceTest.bizBlueprint().withMaterials(List.of("자료/검토 안내.pdf", "자료/운영 메모.pdf"),
                List.of(new BlueprintDto.Filler("자료/시설 점검 기록.pdf", "시설 점검"), new BlueprintDto.Filler("자료/행사 운영 기록.pdf", "사내 행사")));
        String first = bp.fillers().getFirst().path();
        FillerDto before = new FillerDto(bp.fillers().stream().map(f -> new FileDraft(f.path(), "옛 " + f.path())).toList());
        FillerDto fresh = new FillerDto(List.of(new FileDraft(first, "새 글")));
        FillerDto out = FillerService.replaced(before, fresh, bp);
        assertThat(out.files()).hasSameSizeAs(bp.fillers());
        assertThat(out.files().getFirst().content()).isEqualTo("새 글");
        assertThat(out.files().stream().skip(1).allMatch(f -> f.content().startsWith("옛 "))).isTrue();
        Set<String> only = Set.of(first);
        assertThat(FillerService.inputs(bp, java.util.Map.of(first, 800), "", only)).hasSize(1);
    }
}
