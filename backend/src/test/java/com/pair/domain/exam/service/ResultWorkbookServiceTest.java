package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;

class ResultWorkbookServiceTest {

    private static SessionResultService.Row row(int rank, long id, String name, int score, Map<String, Integer> items, Map<ProctorEvent.Type, Long> events) {
        return new SessionResultService.Row(rank, id, name, name + "@t.dev", SessionResultService.State.SUBMITTED, null, null, Instant.parse("2026-12-01T01:00:00Z"),
                score, 100, items, events);
    }

    @Test
    @DisplayName("결과 엑셀: 요약, 응시자 결과, 감독 이벤트 순서이고 번호 제목과 운영 기록 열이 없다")
    void sheetsAndColumns() throws IOException {
        var rows = List.of(
                row(1, 1L, "가", 90, Map.of("A", 50, "B", 40), Map.of(ProctorEvent.Type.PHONE, 2L, ProctorEvent.Type.CONNECTION_LOST, 5L)),
                row(2, 2L, "나", 60, Map.of("A", 20, "B", 40), Map.of()));
        var r = new SessionResultService.Result(1L, "테스트 회차", ExamSession.Phase.ENDED, 2, 2, 2, 2, 75.0,
                List.of(new SessionResultService.Bucket(60, 70, 1), new SessionResultService.Bucket(90, 100, 1)),
                Map.of("A", 35.0, "B", 40.0), Map.of("A", 50.0, "B", 40.0), Map.of("A", 20.0, "B", 40.0),
                Map.of(ProctorEvent.Type.PHONE, 2L, ProctorEvent.Type.CONNECTION_LOST, 5L),
                new SessionResultService.Metrics(null, 0, 0, null), rows);

        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(ResultWorkbookService.build(r)))) {
            assertThat(wb.getSheetName(0)).isEqualTo("요약");
            assertThat(wb.getSheetName(1)).isEqualTo("응시자 결과");
            assertThat(wb.getSheetName(2)).isEqualTo("감독 이벤트");

            Sheet table = wb.getSheet("응시자 결과");
            List<String> head = new java.util.ArrayList<>();
            table.getRow(3).forEach(c -> head.add(c.getStringCellValue()));
            assertThat(head).startsWith("순위", "이름", "이메일", "상태", "총점", "만점", "득점률(%)").contains("강점", "보완할 점", "주의 이벤트");
            assertThat(head).noneMatch(h -> h.startsWith("감독:"));
            assertThat(table.getRow(4).getCell(6).getNumericCellValue()).isEqualTo(90.0);
            assertThat(table.getRow(5).getCell(7 + 3).getStringCellValue()).startsWith("A (평균 대비 -");

            Sheet events = wb.getSheet("감독 이벤트");
            assertThat(events.getRow(3).getCell(0).getStringCellValue()).isEqualTo("가");
            assertThat(events.getRow(3).getCell(2).getNumericCellValue()).as("연결 끊김은 합계에서 뺀다").isEqualTo(2.0);
        }
    }
}
