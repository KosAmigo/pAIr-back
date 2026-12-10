package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.service.VariantTextService.Decl;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 18차 검토의 작은 고칠 점 4개: CSV 따옴표 칸, 언어판 인자 이름, ID 쓰는 법, 20분 과제의 시각 경계 */
class DevPolishTest {

    @Test
    @DisplayName("CSV: 가운데점 칸은 쉼표로 바꾸고 따옴표로 감싸며 앞 공백을 뗀다")
    void csvCellsAreQuoted() {
        String raw = "date,item,count\n2026-03-12,목공,2\n2026-03-13, 하람 03-01 신청·03-03 취소,3\n2026-03-14,\"수채화, 윤서\", 1";
        String tidy = ArtifactService.tidyCsv(raw);
        assertThat(tidy).doesNotContain("·");
        assertThat(tidy.split("\n")).containsExactly(
                "date,item,count",
                "2026-03-12,목공,2",
                "2026-03-13,\"하람 03-01 신청, 03-03 취소\",3",
                "2026-03-14,\"수채화, 윤서\",1");
        assertThat(ArtifactService.csvCells("a,\"b, \"\"c\"\"\",d")).containsExactly("a", "b, \"c\"", "d");
    }

    @Test
    @DisplayName("CSV 틀 검사는 따옴표 칸 안의 쉼표를 칸으로 세지 않는다")
    void quotedCommaIsNotAColumn() {
        String csv = "date,item,count\n1,\"a, b\",2\n2,c,3\n3,d,4\n4,e,5";
        assertThat(ArtifactService.formProblem(ArtifactService.DATA_CSV, csv)).isNull();
        assertThat(ArtifactService.formProblem(ArtifactService.DATA_CSV, csv.replace("\"a, b\"", "a, b"))).isNotNull();
    }

    @Test
    @DisplayName("언어판 입출력 형식 줄의 인자 이름이 그 언어판 선언의 이름으로 바뀐다")
    void commandLineParamsFollowVariant() {
        List<Decl> decls = List.of(new Decl("OrderDesk", "record_order", List.of("receipt_id: str", "amount: int"), List.of("receipt_id", "amount"), "None"));
        String line = "- `ADD receiptId amount`: `recordOrder(receiptId, amount)` 을 부릅니다. 출력 없음 (값: 접수 번호)";
        assertThat(TranslationService.commandLineParams(line, decls))
                .isEqualTo("- `ADD receipt_id amount`: `recordOrder(receipt_id, amount)` 을 부릅니다. 출력 없음 (값: 접수 번호)");
        assertThat(TranslationService.commandLineParams(line, List.of())).isEqualTo(line);
        assertThat(TranslationService.commandLineParams("- `POINTS`: `points()` 을 부릅니다.", decls)).isEqualTo("- `POINTS`: `points()` 을 부릅니다.");
    }

    @Test
    @DisplayName("ioLines: Python 은 인자 이름과 메서드 이름을 같이, Java 는 그대로")
    void ioLinesRenamesForPython() {
        CommandListDto list = new CommandListDto("OrderDesk", "order.OrderDesk", "", "", "", "", "", List.of(),
                List.of(new Command("ADD", Kind.ACTION, List.of(ArgType.STRING, ArgType.INT), "recordOrder", Output.NONE, null)));
        String line = "- `ADD receiptId amount`: `recordOrder(receiptId, amount)` 을 부릅니다. 출력 없음";
        List<String> reqs = List.of("입력 형식: 프로그램은 ...", line);
        var files = List.of(new com.pair.domain.taskgen.dto.DevDraftDto.FileDraft("src/order/order_desk.py",
                "class OrderDesk:\n    def record_order(self, receipt_id: str, amount: int) -> None:\n        pass\n"));
        List<String> py = TranslationService.ioLines(reqs, list, com.pair.infra.sandbox.SourceLanguage.PYTHON, files);
        assertThat(py.get(1)).isEqualTo("- `ADD receipt_id amount`: `record_order(receipt_id, amount)` 을 부릅니다. 출력 없음");
        assertThat(TranslationService.ioLines(reqs, list, com.pair.infra.sandbox.SourceLanguage.JAVA, files)).isEqualTo(reqs);
    }

    @Test
    @DisplayName("ID 쓰는 법: 기록 문장 안에 넣고 화자 반복과 ID만 있는 문장, 행 형식 혼재를 막는다")
    void idWritingGuidance() {
        CommandListDto list = new CommandListDto("OrderDesk", "order.OrderDesk", "", "", "", "", "", List.of(),
                List.of(new Command("ADD", Kind.ACTION, List.of(ArgType.STRING), "recordOrder", Output.NONE, null)));
        String line = OutputIdService.writingLine(list, List.of("기존: OrderDesk.recordOrder(String receiptId): void"));
        assertThat(line).contains("inside a sentence or row the artifact already has", "never add a separate sentence whose only content is an id", "every row names its record the same way");
        assertThat(line).doesNotContain("next to the people's names");
    }

    @Test
    @DisplayName("사례 프롬프트: 시각 컷오프의 가장 늦은 값은 근거가 결과를 말할 때만 required 에 넣는다")
    void latestCutoffValueRule() {
        assertThat(OutputPromptService.CASES).contains("Latest allowed time (cutoffs)", "16:59", "only when a basis sentence states that result");
    }
}
