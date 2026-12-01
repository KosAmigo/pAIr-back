package com.pair.domain.taskgen.service;

import com.pair.infra.xlsx.XlsxRosterService;

import com.pair.domain.taskgen.dto.DevDraftDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 비개발 과제의 CSV 자료. 검산식(v(...))이 읽는 표와 칸 수 검사에 쓴다 */
public final class BizTableService implements CalcParserService.Tables {

    private final Map<String, List<List<String>>> tables = new LinkedHashMap<>();

    @SuppressWarnings("ConstantValue") // 모델 JSON 배열에 null 원소가 올 수 있어 남긴다
    public BizTableService(List<DevDraftDto.FileDraft> csvFiles) {
        for (var f : csvFiles == null ? List.<DevDraftDto.FileDraft>of() : csvFiles) {
            if (f != null && f.path() != null && f.content() != null) tables.put(f.path(), parseCsv(f.content()));
        }
    }

    Map<String, List<List<String>>> all() {
        return tables;
    }

    /**
     * 쉼표 구분 표. 공용 CSV 파서(RFC 4180, BOM 제거, 칸 중간 따옴표는 글자)를 쓰고 빈 줄은 건너뛴다.
     * AI 가 만든 자료라 따옴표가 안 닫혀도 오류 대신 끝까지를 한 칸으로 읽는다
     */
    public static List<List<String>> parseCsv(String text) {
        return XlsxRosterService.parseCsv(text.strip(), true).stream().filter(r -> !XlsxRosterService.isBlankRecord(r)).toList();
    }

    /** "8,430", "34%", "62000명" 같은 칸을 숫자로. 숫자가 아니면 null */
    public static Double num(String s) {
        if (s == null) return null;
        String v = s.replaceAll("[,\\s원%명건개]", "");
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public double value(String path, String where, String column) {
        List<List<String>> rows = tables.get(path);
        if (rows == null || rows.isEmpty()) throw new IllegalArgumentException("없는 CSV 입니다: " + path);
        List<String> head = rows.getFirst().stream().map(String::strip).toList();
        List<int[]> idxAndVal = new ArrayList<>();
        List<String> vals = new ArrayList<>();
        for (String cond : where.split(";")) {
            if (cond.isBlank()) continue;
            String[] kv = cond.split("=", 2);
            if (kv.length != 2) throw new IllegalArgumentException("조건 형식이 올바르지 않습니다: " + cond);
            int k = head.indexOf(kv[0].strip());
            if (k < 0) throw new IllegalArgumentException(path + " 에 없는 열입니다: " + kv[0].strip());
            idxAndVal.add(new int[] {k});
            vals.add(kv[1].strip());
        }
        int col = head.indexOf(column.strip());
        if (col < 0) throw new IllegalArgumentException(path + " 에 없는 열입니다: " + column.strip());
        List<String> hit = null;
        int count = 0;
        for (List<String> r : rows.subList(1, rows.size())) {
            boolean ok = true;
            for (int i = 0; i < idxAndVal.size(); i++) {
                int k = idxAndVal.get(i)[0];
                if (k >= r.size() || !r.get(k).strip().equals(vals.get(i))) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                count++;
                hit = r;
            }
        }
        if (count != 1) throw new IllegalArgumentException(path + " " + where + ": 조건에 맞는 행이 " + count + "개입니다 (1개여야 함)");
        Double n = col < hit.size() ? num(hit.get(col)) : null;
        if (n == null) throw new IllegalArgumentException(path + " " + where + ": '" + column + "' 칸이 숫자가 아닙니다");
        return n;
    }
}
