package com.pair.domain.exam.service;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pair.infra.xlsx.XlsxRosterService;
import com.pair.infra.xlsx.XlsxStyleService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.ComparisonOperator;
import org.apache.poi.ss.usermodel.ConditionalFormattingRule;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.SheetConditionalFormatting;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xddf.usermodel.XDDFColor;
import org.apache.poi.xddf.usermodel.XDDFSolidFillProperties;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFNumericalDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFValueAxis;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFChart;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;

/**
 * 회차 결과 엑셀. 평가자가 판단하는 순서대로 시트를 둔다.
 * 1) 요약: 핵심 숫자, 총점 분포 차트, 역량별 평균과 상하위 격차, 주의가 필요한 응시자
 * 2) 응시자 결과: 순위, 총점, 득점률, 역량별 점수, 강점, 보완점, 주의 이벤트 수
 * 3) 감독 이벤트: 실제로 일어난 종류만, 있는 응시자만 (연결 상태 기록은 제외)
 */
final class ResultWorkbookService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(KST);
    private static final int TABLE_HEADER_ROW = 3;
    private static final int ATTENTION_LIST = 5;
    /** 점수와 상관없는 연결·운영 기록. 평가 판단용 감독 이벤트에서 뺀다 */
    private static final Set<ProctorEvent.Type> OPERATIONAL = EnumSet.of(ProctorEvent.Type.CONNECTION_LOST, ProctorEvent.Type.LINK_EXPIRED,
            ProctorEvent.Type.LINK_RESTORED, ProctorEvent.Type.SCREEN_RESTARTED, ProctorEvent.Type.PHONE_DISCONNECTED,
            ProctorEvent.Type.SUPERVISION_PAUSED);

    private ResultWorkbookService() {}

    static byte[] build(SessionResultService.Result r) {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XlsxStyleService st = new XlsxStyleService(wb);
            summary(wb, st, r);
            table(wb, st, r);
            events(wb, st, r);
            wb.getProperties().getCoreProperties().setTitle("pAIr 회차 결과 - " + r.title());
            wb.getProperties().getCoreProperties().setCreator("pAIr");
            return XlsxRosterService.toBytes(wb);
        } catch (IOException e) {
            throw new IllegalStateException("결과 파일을 만들지 못했습니다.", e);
        }
    }

    private static List<SessionResultService.Row> scoredRows(SessionResultService.Result r) {
        return r.rows().stream().filter(x -> x.score() != null).toList();
    }

    private static long attention(SessionResultService.Row row) {
        return row.events().entrySet().stream().filter(e -> !OPERATIONAL.contains(e.getKey())).mapToLong(Map.Entry::getValue).sum();
    }

    private static void summary(XSSFWorkbook wb, XlsxStyleService st, SessionResultService.Result r) {
        XSSFSheet sh = wb.createSheet("요약");
        sh.setDisplayGridlines(false);
        sh.setTabColor(XlsxStyleService.BRAND);
        XlsxRosterService.widths(sh, 18, 14, 14, 14, 14, 14);

        XSSFCellStyle title = st.style(st.font(20, true, XlsxStyleService.WHITE, false), XlsxStyleService.BRAND, HorizontalAlignment.LEFT, false, false);
        title.setIndention((short) 1);
        st.band(sh, 0, 5, "pAIr   회차 결과", title, 44);
        XSSFCellStyle sub = st.style(st.font(12, true, XlsxStyleService.BRAND_DARK, false), XlsxStyleService.BRAND_SOFT, HorizontalAlignment.LEFT, false, false);
        sub.setIndention((short) 1);
        st.band(sh, 1, 5, r.title() + "   " + phase(r.phase()), sub, 30);
        sh.createRow(2).setHeightInPoints(10);

        List<SessionResultService.Row> scored = scoredRows(r);
        Integer best = scored.stream().map(SessionResultService.Row::score).max(Integer::compare).orElse(null);
        Integer worst = scored.stream().map(SessionResultService.Row::score).min(Integer::compare).orElse(null);
        long attentionPeople = r.rows().stream().filter(x -> attention(x) > 0).count();
        String[] labels = {"평균 총점", "최고 점수", "최저 점수", "채점 완료", "제출", "주의 이벤트 응시자"};
        Object[] values = {r.average(), best, worst, r.scored() + " / " + r.participants(), r.submitted() + " / " + r.participants(), attentionPeople};
        XSSFCellStyle label = st.style(st.font(10, true, XlsxStyleService.MUTED, false), XlsxStyleService.ZEBRA, HorizontalAlignment.CENTER, true, false);
        XSSFCellStyle big = st.style(st.font(20, true, XlsxStyleService.BRAND, false), XlsxStyleService.WHITE, HorizontalAlignment.CENTER, true, false);
        XSSFCellStyle bigNum = st.withFormat(big, st.font(20, true, XlsxStyleService.BRAND, false), null, "0.#");
        Row lr = sh.createRow(3);
        lr.setHeightInPoints(22);
        Row vr = sh.createRow(4);
        vr.setHeightInPoints(40);
        for (int c = 0; c < labels.length; c++) {
            text(lr, c, labels[c], label);
            Cell v = vr.createCell(c);
            if (values[c] instanceof Number n) {
                v.setCellValue(n.doubleValue());
                v.setCellStyle(bigNum);
            } else {
                v.setCellValue(values[c] == null ? "-" : String.valueOf(values[c]));
                v.setCellStyle(big);
            }
        }
        sh.createRow(5).setHeightInPoints(14);

        int row = 6;
        row = distribution(sh, st, r, row);
        row = itemAverages(sh, st, r, row + 1);
        attentionList(sh, st, r, row + 1);
        XlsxRosterService.printSetup(sh, 0, "pAIr 실전 시험 플랫폼", "pAIr");
    }

    private static void sectionTitle(XSSFSheet sh, XlsxStyleService st, int row, String text) {
        XSSFCellStyle s = st.style(st.font(13, true, XlsxStyleService.INK, false), null, HorizontalAlignment.LEFT, false, false);
        Row r = sh.createRow(row);
        r.setHeightInPoints(26);
        Cell c = r.createCell(0);
        c.setCellValue(text);
        c.setCellStyle(s);
    }

    private static XSSFCellStyle tableHead(XlsxStyleService st) {
        return st.style(st.font(11, true, XlsxStyleService.WHITE, false), XlsxStyleService.INK, HorizontalAlignment.CENTER, true, false);
    }

    private static int distribution(XSSFSheet sh, XlsxStyleService st, SessionResultService.Result r, int start) {
        sectionTitle(sh, st, start, "총점 분포 (만점 대비 %)");
        XSSFCellStyle head = tableHead(st);
        XSSFCellStyle cell = st.style(st.font(11, false, XlsxStyleService.INK, false), XlsxStyleService.WHITE, HorizontalAlignment.CENTER, true, false);
        Row h = sh.createRow(start + 1);
        text(h, 0, "구간", head);
        text(h, 1, "인원", head);
        int first = start + 2;
        int i = 0;
        for (SessionResultService.Bucket b : r.distribution()) {
            Row row = sh.createRow(first + i++);
            text(row, 0, b.from() + " ~ " + b.to() + "%", cell);
            num(row, 1, b.count(), cell);
        }
        int last = first + i - 1;
        if (i > 0) barChart(sh, first, last, start + 1);
        return Math.max(last, start + 14) + 1;
    }

    /** 점수 분포 막대그래프 (표 오른쪽) */
    private static void barChart(XSSFSheet sh, int first, int last, int top) {
        XSSFDrawing drawing = sh.createDrawingPatriarch();
        XSSFClientAnchor anchor = drawing.createAnchor(0, 0, 0, 0, 2, top, 6, top + 14);
        XSSFChart chart = drawing.createChart(anchor);
        chart.setTitleText("총점 분포");
        chart.setTitleOverlay(false);
        XDDFCategoryAxis bottom = chart.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFValueAxis left = chart.createValueAxis(AxisPosition.LEFT);
        left.setMinimum(0);
        XDDFDataSource<String> cats = XDDFDataSourcesFactory.fromStringCellRange(sh, new CellRangeAddress(first, last, 0, 0));
        XDDFNumericalDataSource<Double> vals = XDDFDataSourcesFactory.fromNumericCellRange(sh, new CellRangeAddress(first, last, 1, 1));
        XDDFBarChartData data = (XDDFBarChartData) chart.createData(ChartTypes.BAR, bottom, left);
        data.setBarDirection(BarDirection.COL);
        XDDFBarChartData.Series series = (XDDFBarChartData.Series) data.addSeries(cats, vals);
        series.setTitle("인원", null);
        series.setFillProperties(new XDDFSolidFillProperties(XDDFColor.from(new byte[] {(byte) 0x6C, (byte) 0x47, (byte) 0xFF})));
        chart.plot(data);
    }

    /** 역량별 평균, 상위 25%와 하위 25% 평균, 둘의 격차(변별력) */
    private static int itemAverages(XSSFSheet sh, XlsxStyleService st, SessionResultService.Result r, int start) {
        if (r.itemAverages().isEmpty()) return start;
        sectionTitle(sh, st, start, "역량별 점수");
        XSSFCellStyle head = tableHead(st);
        XSSFCellStyle key = st.style(st.font(11, false, XlsxStyleService.INK, false), XlsxStyleService.WHITE, HorizontalAlignment.LEFT, true, false);
        XSSFCellStyle num = st.withFormat(st.style(st.font(11, false, XlsxStyleService.INK, false), XlsxStyleService.WHITE, HorizontalAlignment.CENTER, true, false),
                st.font(11, false, XlsxStyleService.INK, false), null, "0.0");
        Row h = sh.createRow(start + 1);
        text(h, 0, "역량", head);
        text(h, 1, "전체 평균", head);
        text(h, 2, "상위 25%", head);
        text(h, 3, "하위 25%", head);
        text(h, 4, "격차", head);
        int row = start + 2;
        for (Map.Entry<String, Double> e : r.itemAverages().entrySet()) {
            Row x = sh.createRow(row++);
            Double top = r.topItemAverages().get(e.getKey());
            Double bottom = r.bottomItemAverages().get(e.getKey());
            text(x, 0, e.getKey(), key);
            num(x, 1, e.getValue(), num);
            optional(x, 2, top, num);
            optional(x, 3, bottom, num);
            optional(x, 4, top == null || bottom == null ? null : top - bottom, num);
        }
        return row;
    }

    /** 감독 이벤트가 많은 응시자 상위. 이벤트는 참고 자료이고 부정행위를 확정하지 않는다 */
    private static void attentionList(XSSFSheet sh, XlsxStyleService st, SessionResultService.Result r, int start) {
        List<SessionResultService.Row> list = r.rows().stream().filter(x -> attention(x) > 0)
                .sorted(Comparator.comparingLong(ResultWorkbookService::attention).reversed()).limit(ATTENTION_LIST).toList();
        if (list.isEmpty()) return;
        sectionTitle(sh, st, start, "감독 이벤트가 많은 응시자 (참고용, 부정행위 확정 아님)");
        XSSFCellStyle head = tableHead(st);
        XSSFCellStyle key = st.style(st.font(11, false, XlsxStyleService.INK, false), XlsxStyleService.WHITE, HorizontalAlignment.LEFT, true, false);
        XSSFCellStyle cell = st.style(st.font(11, false, XlsxStyleService.INK, false), XlsxStyleService.WHITE, HorizontalAlignment.CENTER, true, false);
        Row h = sh.createRow(start + 1);
        text(h, 0, "이름", head);
        text(h, 1, "순위", head);
        text(h, 2, "총점", head);
        text(h, 3, "이벤트 수", head);
        int row = start + 2;
        for (SessionResultService.Row p : list) {
            Row x = sh.createRow(row++);
            text(x, 0, p.name(), key);
            if (p.rank() == 0) text(x, 1, "", cell);
            else num(x, 1, p.rank(), cell);
            optional(x, 2, p.score(), cell);
            num(x, 3, attention(p), cell);
        }
    }

    private static void table(XSSFWorkbook wb, XlsxStyleService st, SessionResultService.Result r) {
        XSSFSheet sh = wb.createSheet("응시자 결과");
        sh.setDisplayGridlines(false);
        sh.setTabColor(XlsxStyleService.INK);

        List<String> itemKeys = new ArrayList<>(r.itemAverages().keySet());
        List<String> head = new ArrayList<>(List.of("순위", "이름", "이메일", "상태", "총점", "만점", "득점률(%)"));
        head.addAll(itemKeys);
        int itemStart = 7;
        head.addAll(List.of("강점", "보완할 점", "주의 이벤트", "제출 시각"));
        int lastCol = head.size() - 1;
        int eventCol = itemStart + itemKeys.size() + 2;

        XSSFCellStyle title = st.style(st.font(18, true, XlsxStyleService.WHITE, false), XlsxStyleService.BRAND, HorizontalAlignment.LEFT, false, false);
        title.setIndention((short) 1);
        st.band(sh, 0, lastCol, "pAIr   응시자별 결과   " + r.title(), title, 40);
        XSSFCellStyle sub = st.style(st.font(10, false, XlsxStyleService.BRAND_DARK, false), XlsxStyleService.BRAND_SOFT, HorizontalAlignment.LEFT, false, false);
        sub.setIndention((short) 1);
        st.band(sh, 1, lastCol, "대상자 " + r.participants() + "명, 제출 " + r.submitted() + "명, 채점 완료 " + r.scored()
                + "명. 강점과 보완할 점은 이 회차 평균과 비교한 역량입니다. 감독 이벤트는 참고 자료이며 부정행위를 확정하지 않습니다.", sub, 24);
        sh.createRow(2).setHeightInPoints(8);

        XSSFCellStyle headStyle = tableHead(st);
        Row hr = sh.createRow(TABLE_HEADER_ROW);
        hr.setHeightInPoints(30);
        for (int c = 0; c < head.size(); c++) text(hr, c, head.get(c), headStyle);

        XSSFCellStyle[] left = {body(st, XlsxStyleService.WHITE, HorizontalAlignment.LEFT, null), body(st, XlsxStyleService.ZEBRA, HorizontalAlignment.LEFT, null)};
        XSSFCellStyle[] center = {body(st, XlsxStyleService.WHITE, HorizontalAlignment.CENTER, null), body(st, XlsxStyleService.ZEBRA, HorizontalAlignment.CENTER, null)};
        XSSFCellStyle[] number = {body(st, XlsxStyleService.WHITE, HorizontalAlignment.CENTER, "0.##"), body(st, XlsxStyleService.ZEBRA, HorizontalAlignment.CENTER, "0.##")};
        XSSFCellStyle[] whole = {body(st, XlsxStyleService.WHITE, HorizontalAlignment.CENTER, "0"), body(st, XlsxStyleService.ZEBRA, HorizontalAlignment.CENTER, "0")};

        int i = TABLE_HEADER_ROW + 1;
        for (SessionResultService.Row row : r.rows()) {
            int z = (i - TABLE_HEADER_ROW) % 2 == 0 ? 1 : 0;
            Row x = sh.createRow(i++);
            x.setHeightInPoints(22);
            int c = 0;
            if (row.rank() == 0) text(x, c++, "", center[z]);
            else num(x, c++, row.rank(), center[z]);
            text(x, c++, row.name(), left[z]);
            text(x, c++, row.email(), left[z]);
            text(x, c++, state(row.state()), center[z]);
            optional(x, c++, row.score(), number[z]);
            optional(x, c++, row.maxScore(), number[z]);
            optional(x, c++, row.score() == null || row.maxScore() == null || row.maxScore() == 0 ? null : 100.0 * row.score() / row.maxScore(), whole[z]);
            for (String k : itemKeys) optional(x, c++, row.items().get(k), number[z]);
            text(x, c++, extreme(r, row, true), left[z]);
            text(x, c++, extreme(r, row, false), left[z]);
            num(x, c++, attention(row), center[z]);
            text(x, c, when(row.submittedAt()), center[z]);
        }

        int lastRow = Math.max(i - 1, TABLE_HEADER_ROW + 1);
        conditional(sh, lastRow, eventCol);
        int[] fixed = {7, 14, 28, 11, 9, 9, 11};
        for (int c = 0; c < head.size(); c++) {
            int chars = c < fixed.length ? fixed[c] : c >= itemStart + itemKeys.size() && c < eventCol ? 26 : c == lastCol ? 18 : 14;
            sh.setColumnWidth(c, chars * 256 + 512);
        }
        sh.createFreezePane(2, TABLE_HEADER_ROW + 1);
        sh.setAutoFilter(new CellRangeAddress(TABLE_HEADER_ROW, lastRow, 0, lastCol));
        XlsxRosterService.printSetup(sh, TABLE_HEADER_ROW, "pAIr 실전 시험 플랫폼", "pAIr");
    }

    /** 이 회차 평균보다 가장 높은(또는 가장 낮은) 역량. 역량이 둘 미만이거나 점수가 없으면 빈칸 */
    private static String extreme(SessionResultService.Result r, SessionResultService.Row row, boolean high) {
        if (row.items().size() < 2) return "";
        String pick = null;
        double pickGap = 0;
        for (Map.Entry<String, Integer> e : row.items().entrySet()) {
            Double avg = r.itemAverages().get(e.getKey());
            if (avg == null) continue;
            double gap = e.getValue() - avg;
            if (pick == null || (high ? gap > pickGap : gap < pickGap)) {
                pick = e.getKey();
                pickGap = gap;
            }
        }
        if (pick == null || (high ? pickGap <= 0 : pickGap >= 0)) return "";
        return pick + " (평균 대비 " + (pickGap > 0 ? "+" : "") + String.format("%.1f", pickGap) + ")";
    }

    /** 감독 이벤트 시트: 한 번이라도 일어난 종류만 열로 두고, 이벤트가 있는 응시자만 많은 순으로 */
    private static void events(XSSFWorkbook wb, XlsxStyleService st, SessionResultService.Result r) {
        List<ProctorEvent.Type> types = new ArrayList<>();
        for (ProctorEvent.Type t : ProctorEvent.Type.values()) {
            if (!OPERATIONAL.contains(t) && r.eventTotals().getOrDefault(t, 0L) > 0) types.add(t);
        }
        if (types.isEmpty()) return;
        XSSFSheet sh = wb.createSheet("감독 이벤트");
        sh.setDisplayGridlines(false);
        sh.setTabColor(XlsxStyleService.GRAY_SOFT);
        int lastCol = 2 + types.size();
        XSSFCellStyle title = st.style(st.font(16, true, XlsxStyleService.WHITE, false), XlsxStyleService.INK, HorizontalAlignment.LEFT, false, false);
        title.setIndention((short) 1);
        st.band(sh, 0, lastCol, "감독 이벤트   참고 자료이며 부정행위를 확정하지 않습니다", title, 36);
        sh.createRow(1).setHeightInPoints(8);

        XSSFCellStyle headStyle = tableHead(st);
        Row hr = sh.createRow(2);
        hr.setHeightInPoints(30);
        text(hr, 0, "이름", headStyle);
        text(hr, 1, "순위", headStyle);
        text(hr, 2, "합계", headStyle);
        for (int c = 0; c < types.size(); c++) text(hr, 3 + c, SessionResultService.eventLabel(types.get(c)), headStyle);
        XSSFCellStyle left = body(st, XlsxStyleService.WHITE, HorizontalAlignment.LEFT, null);
        XSSFCellStyle center = body(st, XlsxStyleService.WHITE, HorizontalAlignment.CENTER, null);

        int i = 3;
        List<SessionResultService.Row> list = r.rows().stream().filter(x -> attention(x) > 0)
                .sorted(Comparator.comparingLong(ResultWorkbookService::attention).reversed()).toList();
        for (SessionResultService.Row row : list) {
            Row x = sh.createRow(i++);
            x.setHeightInPoints(22);
            text(x, 0, row.name(), left);
            if (row.rank() == 0) text(x, 1, "", center);
            else num(x, 1, row.rank(), center);
            num(x, 2, attention(row), center);
            for (int c = 0; c < types.size(); c++) num(x, 3 + c, row.events().getOrDefault(types.get(c), 0L), center);
        }
        if (!list.isEmpty()) {
            ConditionalFormattingRule ev = sh.getSheetConditionalFormatting().createConditionalFormattingRule(ComparisonOperator.GT, "0");
            ev.createPatternFormatting().setFillBackgroundColor(XlsxStyleService.CAUTION_SOFT);
            ev.createFontFormatting().setFontColor(XlsxStyleService.ALERT);
            sh.getSheetConditionalFormatting().addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(3, i - 1, 3, lastCol)}, ev);
        }
        XlsxRosterService.widths(sh, 14, 7, 8);
        for (int c = 3; c <= lastCol; c++) sh.setColumnWidth(c, 14 * 256 + 512);
        sh.createFreezePane(1, 3);
        XlsxRosterService.printSetup(sh, 2, "pAIr 실전 시험 플랫폼", "pAIr");
    }

    private static XSSFCellStyle body(XlsxStyleService st, org.apache.poi.xssf.usermodel.XSSFColor fill, HorizontalAlignment h, String format) {
        XSSFCellStyle base = st.style(st.font(11, false, XlsxStyleService.INK, false), fill, h, true, false);
        return format == null ? base : st.withFormat(base, st.font(11, false, XlsxStyleService.INK, false), null, format);
    }

    /** 상태(제출 초록, 미입장 회색, 응시 중 파랑), 총점 색 단계, 주의 이벤트가 있는 칸 강조 */
    private static void conditional(XSSFSheet sh, int lastRow, int eventCol) {
        final int stateCol = 3;
        final int scoreCol = 4;
        int first = TABLE_HEADER_ROW + 1;
        SheetConditionalFormatting cf = sh.getSheetConditionalFormatting();
        String[][] states = {{"제출", "S"}, {"미입장", "G"}, {"응시 중", "B"}, {"대기", "B"}};
        for (String[] s : states) {
            ConditionalFormattingRule rule = cf.createConditionalFormattingRule(ComparisonOperator.EQUAL, "\"" + s[0] + "\"");
            rule.createPatternFormatting().setFillBackgroundColor(switch (s[1]) {
                case "S" -> XlsxStyleService.SIGNAL_SOFT;
                case "G" -> XlsxStyleService.GRAY_SOFT;
                default -> XlsxStyleService.BLUE_SOFT;
            });
            if ("S".equals(s[1])) rule.createFontFormatting().setFontColor(XlsxStyleService.SIGNAL);
            cf.addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(first, lastRow, stateCol, stateCol)}, rule);
        }
        ConditionalFormattingRule scoreHigh = cf.createConditionalFormattingRule(ComparisonOperator.GE, "80");
        org.apache.poi.ss.usermodel.FontFormatting highFont = scoreHigh.createFontFormatting();
        highFont.setFontColor(XlsxStyleService.SIGNAL);
        highFont.setFontStyle(false, true);
        cf.addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(first, lastRow, scoreCol, scoreCol)}, scoreHigh);
        ConditionalFormattingRule scoreLow = cf.createConditionalFormattingRule(ComparisonOperator.LT, "50");
        scoreLow.createFontFormatting().setFontColor(XlsxStyleService.ALERT);
        cf.addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(first, lastRow, scoreCol, scoreCol)}, scoreLow);
        ConditionalFormattingRule ev = cf.createConditionalFormattingRule(ComparisonOperator.GT, "0");
        ev.createPatternFormatting().setFillBackgroundColor(XlsxStyleService.CAUTION_SOFT);
        ev.createFontFormatting().setFontColor(XlsxStyleService.ALERT);
        cf.addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(first, lastRow, eventCol, eventCol)}, ev);
    }

    private static String state(SessionResultService.State s) {
        return switch (s) {
            case NOT_ENTERED -> "미입장";
            case WAITING -> "대기";
            case SOLVING -> "응시 중";
            case SUBMITTED -> "제출";
        };
    }

    private static String phase(ExamSession.Phase p) {
        return switch (p) {
            case UPCOMING -> "시작 전";
            case LIVE -> "진행 중";
            case ENDED -> "종료";
            case CANCELED -> "취소";
        };
    }

    private static String when(Instant t) {
        return t == null ? "" : WHEN.format(t);
    }

    /** 문자열 셀로만 넣으므로 엑셀이 수식으로 해석하지 않는다 */
    private static void text(Row row, int col, String v, XSSFCellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(v == null ? "" : v);
        c.setCellStyle(style);
    }

    private static void num(Row row, int col, Number v, XSSFCellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(v.doubleValue());
        c.setCellStyle(style);
    }

    private static void optional(Row row, int col, Number v, XSSFCellStyle style) {
        if (v == null) row.createCell(col).setCellStyle(style);
        else num(row, col, v, style);
    }
}
