package com.pair.infra.xlsx;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import com.pair.global.error.BusinessException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

public final class XlsxRosterService {

    /** 압축을 푼 뒤 파일 하나(시트 XML 등)의 크기 상한. 명단은 수천 행이어도 1MB 안쪽이다 */
    public static final long MAX_ENTRY_BYTES = 10L * 1024 * 1024;

    static {
        // 올린 xlsx 는 ZIP 이라 작게 압축한 큰 파일(압축 폭탄)로 메모리를 채울 수 있다. 파일 하나가 이 크기를 넘으면 POI 가 읽다가 멈춘다
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_BYTES);
    }

    private XlsxRosterService() {}

    /** 한 행을 DTO로 바꾼다. excelRow 는 엑셀 행 번호(1부터), values 는 찾은 열의 값(trim 됨) 순서 */
    @FunctionalInterface
    public interface RowMapper<T> {
        T map(int excelRow, List<String> values);
    }

    /**
     * CSV 를 레코드(칸 목록)로 나눈다. RFC 4180: 칸 맨 앞의 따옴표만 따옴표 칸을 열고(칸 중간 따옴표는 글자 그대로),
     * 따옴표 안에서는 쉼표·줄바꿈이 글자이며 ""는 따옴표 하나다. 맨 앞 BOM 은 버리고, 줄 끝은 LF·CRLF·CR 모두 된다.
     * 빈 줄도 레코드(칸 하나, 빈 문자열)로 남겨 줄 번호가 어긋나지 않게 한다. 따옴표가 닫히지 않으면 IllegalArgumentException.
     */
    public static List<List<String>> parseCsv(String text) {
        return parseCsv(text, false);
    }

    /**
     * lenient=true 면 닫히지 않은 따옴표를 오류로 보지 않고 끝까지를 한 칸으로 읽는다(AI 가 만든 자료처럼 사람이 고칠 수 없는 글용).
     */
    public static List<List<String>> parseCsv(String text, boolean lenient) {
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int start = !text.isEmpty() && text.charAt(0) == '\uFEFF' ? 1 : 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cell.append(c);
                }
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                out.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
            }
        }
        if (quoted && !lenient) throw new XlsxFormatException("CSV 따옴표가 닫히지 않았습니다.");
        if (!cell.isEmpty() || !row.isEmpty()) {
            row.add(cell.toString());
            out.add(row);
        }
        return out;
    }

    /** 칸 중 하나라도 글이 있는 레코드인가(빈 줄, 엑셀이 끝에 붙이는 ",,"는 false) */
    public static boolean hasContent(List<String> record) {
        return !record.stream().allMatch(String::isBlank);
    }

    /**
     * 올린 CSV 파일의 글. UTF-8(BOM 있어도 됨)을 먼저 보고, 깨지면 엑셀 한글판 기본 저장 형식인 MS949 로 읽는다.
     */
    public static String decodeCsv(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, MS949);
        }
    }

    private static final Charset MS949 = Charset.forName("MS949");

    /** xlsx 는 ZIP 이라 "PK" 로 시작한다 */
    public static boolean isXlsx(byte[] bytes) {
        return bytes != null && bytes.length > 2 && bytes[0] == 'P' && bytes[1] == 'K';
    }

    /**
     * 첫 시트의 앞 headerSearchRows 행에서 머리글 행을 찾고 그 아래를 읽는다.
     *
     * @param findColumns 한 행의 셀 값(빈 칸은 "")으로 열 위치들을 돌려준다. 머리글 행이 아니면 null
     * @param emailIndex 찾은 열 중 이메일의 순서. 예시 이메일 행을 건너뛰는 데 쓴다
     * @param maxRows 0 이하면 제한 없음
     */
    public static <T> List<T> readRows(byte[] bytes, int headerSearchRows, Function<List<String>, int[]> findColumns,
            String missingHeaderMessage, String sampleEmail, int emailIndex, int maxRows, String tooManyMessage,
            RowMapper<T> mapper) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter();
            int headerRow = -1;
            int[] cols = null;
            for (int i = 0; i <= Math.min(sheet.getLastRowNum(), headerSearchRows) && headerRow < 0; i++) {
                Row r = sheet.getRow(i);
                if (r == null) continue;
                List<String> cells = new ArrayList<>();
                for (Cell c : r) {
                    while (cells.size() < c.getColumnIndex()) cells.add("");
                    cells.add(fmt.formatCellValue(c));
                }
                int[] found = findColumns.apply(cells);
                if (found != null) {
                    headerRow = i;
                    cols = found;
                }
            }
            if (headerRow < 0) throw new XlsxFormatException(missingHeaderMessage);

            List<T> rows = new ArrayList<>();
            for (int i = headerRow + 1; i <= sheet.getLastRowNum(); i++) {
                Row r = sheet.getRow(i);
                if (r == null) continue;
                List<String> values = new ArrayList<>();
                boolean allEmpty = true;
                for (int col : cols) {
                    String v = fmt.formatCellValue(r.getCell(col)).trim();
                    if (!v.isEmpty()) allEmpty = false;
                    values.add(v);
                }
                if (allEmpty) continue;
                if (sampleEmail.equalsIgnoreCase(values.get(emailIndex))) continue; // 지우지 않은 예시 행
                if (maxRows > 0 && rows.size() >= maxRows) throw new XlsxFormatException(tooManyMessage);
                rows.add(mapper.map(i + 1, values));
            }
            return rows;
        } catch (BusinessException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new XlsxFormatException("엑셀 파일을 읽지 못했습니다. 양식을 내려받아 써 주세요.");
        }
    }

    public static void widths(Sheet sh, int... chars) {
        for (int c = 0; c < chars.length; c++) sh.setColumnWidth(c, chars[c] * 256 + 512);
    }

    /**
     * 인쇄: 가로 한 쪽 너비에 맞춘다. headerLeft 가 null 이면 머리글은 비운다. repeatHeaderRow 가 0 이하면 반복 행을 두지 않는다.
     */
    public static void printSetup(Sheet sh, int repeatHeaderRow, String footerLeft, String headerLeft) {
        PrintSetup ps = sh.getPrintSetup();
        ps.setLandscape(true);
        ps.setPaperSize(PrintSetup.A4_PAPERSIZE);
        ps.setFitWidth((short) 1);
        ps.setFitHeight((short) 0);
        sh.setFitToPage(true);
        if (headerLeft != null) sh.getHeader().setLeft(headerLeft);
        sh.getFooter().setLeft(footerLeft);
        sh.getFooter().setRight("&P / &N");
        if (repeatHeaderRow > 0) sh.setRepeatingRows(new CellRangeAddress(repeatHeaderRow, repeatHeaderRow, -1, -1));
    }

    /** "작성 안내" 시트: 제목 띠, 머리(순서·항목·내용), rows 의 {항목, 내용} 행. 인쇄 설정은 부르는 쪽이 한다. */
    public static void guideSheet(XSSFWorkbook wb, XlsxStyleService st, String[][] rows) {
        XSSFSheet sh = wb.createSheet("작성 안내");
        sh.setDisplayGridlines(false);
        sh.setTabColor(XlsxStyleService.MUTED);
        widths(sh, 8, 24, 70);

        XSSFCellStyle title = st.style(st.font(18, true, XlsxStyleService.WHITE, false), XlsxStyleService.BRAND, HorizontalAlignment.LEFT, false, false);
        title.setIndention((short) 1);
        st.band(sh, 0, 2, "작성 안내", title, 40);
        sh.createRow(1).setHeightInPoints(8);

        XSSFCellStyle head = st.style(st.font(11, true, XlsxStyleService.WHITE, false), XlsxStyleService.INK, HorizontalAlignment.CENTER, true, false);
        XSSFCellStyle num = st.style(st.font(11, true, XlsxStyleService.BRAND, false), XlsxStyleService.BRAND_SOFT, HorizontalAlignment.CENTER, true, false);
        XSSFCellStyle key = st.style(st.font(11, true, XlsxStyleService.INK, false), XlsxStyleService.ZEBRA, HorizontalAlignment.LEFT, true, true);
        XSSFCellStyle text = st.style(st.font(11, false, XlsxStyleService.INK, false), XlsxStyleService.WHITE, HorizontalAlignment.LEFT, true, true);

        Row h = sh.createRow(2);
        h.setHeightInPoints(26);
        String[] heads = {"순서", "항목", "내용"};
        for (int c = 0; c < heads.length; c++) {
            Cell cell = h.createCell(c);
            cell.setCellValue(heads[c]);
            cell.setCellStyle(head);
        }
        for (int i = 0; i < rows.length; i++) {
            Row r = sh.createRow(3 + i);
            r.setHeightInPoints(rows[i][1].length() > 60 ? 44 : 26);
            Cell a = r.createCell(0);
            a.setCellValue(i + 1);
            a.setCellStyle(num);
            Cell b = r.createCell(1);
            b.setCellValue(rows[i][0]);
            b.setCellStyle(key);
            Cell c = r.createCell(2);
            c.setCellValue(rows[i][1]);
            c.setCellStyle(text);
        }
    }

    public static byte[] toBytes(Workbook wb) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        wb.write(out);
        return out.toByteArray();
    }
}
