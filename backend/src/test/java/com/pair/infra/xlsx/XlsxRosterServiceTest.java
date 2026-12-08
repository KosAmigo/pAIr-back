package com.pair.infra.xlsx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import com.pair.domain.exam.service.ParticipantCsvService;
import com.pair.domain.exam.service.ParticipantWorkbookService;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class XlsxRosterServiceTest {

    private static byte[] book(int headerRow, String[][] rows) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet sh = wb.createSheet();
            sh.createRow(0).createCell(0).setCellValue("안내 띠");
            sh.createRow(headerRow).createCell(1).setCellValue("이름 *");
            sh.getRow(headerRow).createCell(2).setCellValue("이메일 *");
            for (int i = 0; i < rows.length; i++) {
                if (rows[i] == null) continue;
                var r = sh.createRow(headerRow + 1 + i);
                r.createCell(1).setCellValue(rows[i][0]);
                r.createCell(2).setCellValue(rows[i][1]);
            }
            return XlsxRosterService.toBytes(wb);
        }
    }

    private static List<ParticipantCsvService.CsvRow> read(byte[] b, int max) {
        return ParticipantWorkbookService.readParticipants(b, max);
    }

    @Test
    void headerRowIsFoundBelowIntroBandAndRowNumbersAreExcelRows() throws IOException {
        var rows = read(book(3, new String[][] {{"가", "a@x.com"}, {"나", "b@x.com"}}), 10);
        assertThat(rows).extracting(ParticipantCsvService.CsvRow::line).containsExactly(5, 6);
        assertThat(rows).extracting(ParticipantCsvService.CsvRow::email).containsExactly("a@x.com", "b@x.com");
    }

    @Test
    void emptyAndSampleRowsAreSkipped() throws IOException {
        var rows = read(book(1, new String[][] {{"홍길동", "HONG@example.com"}, {"", ""}, null, {"다", "c@x.com"}}), 10);
        assertThat(rows).extracting(ParticipantCsvService.CsvRow::name).containsExactly("다");
    }

    @Test
    void missingHeaderIsReported() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.createSheet().createRow(0).createCell(0).setCellValue("아무 글");
            byte[] b = XlsxRosterService.toBytes(wb);
            assertThatThrownBy(() -> read(b, 10)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("열을 찾지 못했습니다");
        }
    }

    @Test
    void tooManyRowsIsRejected() throws IOException {
        byte[] b = book(0, new String[][] {{"가", "a@x.com"}, {"나", "b@x.com"}, {"다", "c@x.com"}});
        assertThat(read(b, 3)).hasSize(3);
        assertThatThrownBy(() -> read(b, 2)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("한 번에 2명까지 올릴 수 있습니다.");
    }

    @Test
    void unreadableFileBecomesFriendlyError() {
        byte[] junk = "PK-not-really-xlsx".getBytes();
        assertThatThrownBy(() -> read(junk, 10)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("엑셀 파일을 읽지 못했습니다. 양식을 내려받아 써 주세요.");
    }

    /** 머리글은 정상이고 시트 XML 만 압축 해제 상한을 넘게 부풀린 xlsx (압축률 검사는 통과하는 정도로 반복이 적다) */
    private static byte[] inflatedBook() throws IOException {
        byte[] base = book(0, new String[][] {{"가", "a@x.com"}});
        StringBuilder sheet = new StringBuilder("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");
        sheet.append("<row r=\"1\"><c r=\"B1\" t=\"inlineStr\"><is><t>이름</t></is></c><c r=\"C1\" t=\"inlineStr\"><is><t>이메일</t></is></c></row>");
        int row = 2;
        while (sheet.length() < XlsxRosterService.MAX_ENTRY_BYTES + 1_000_000) {
            sheet.append("<row r=\"").append(row).append("\"><c r=\"A").append(row).append("\" t=\"inlineStr\"><is><t>메모 ")
                    .append(row * 7919L).append("</t></is></c></row>");
            row++;
        }
        sheet.append("</sheetData></worksheet>");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(base)); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                zip.putNextEntry(new ZipEntry(e.getName()));
                zip.write(e.getName().equals("xl/worksheets/sheet1.xml") ? sheet.toString().getBytes(StandardCharsets.UTF_8) : in.readAllBytes());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test
    void sheetThatInflatesPastTheLimitIsRejected() throws IOException {
        byte[] b = inflatedBook();
        assertThatThrownBy(() -> read(b, 10)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("엑셀 파일을 읽지 못했습니다. 양식을 내려받아 써 주세요.");
    }

    @Test
    @SuppressWarnings("ConstantValue")
    void isXlsxChecksZipMagic() {
        assertThat(XlsxRosterService.isXlsx(new byte[] {'P', 'K', 3})).isTrue();
        assertThat(XlsxRosterService.isXlsx("a,b".getBytes())).isFalse();
        assertThat(XlsxRosterService.isXlsx(null)).isFalse();
    }
}
