package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.service.TrapTypeService.SoloRecord;
import com.pair.domain.taskgen.service.TrapTypeService.TrapType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskgen.entity.TaskGenJob;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.domain.taskgen.repository.TaskGenJobRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 자동 생성의 함정 유형 목록 읽기와 배정 규칙 */
class TrapTypeServiceTest {

    private static List<String> ids(List<TrapType> t) {
        return t.stream().map(TrapType::id).toList();
    }

    @Test
    @DisplayName("유형 목록은 설계도 결함 유형 파일에서 읽는다: DEV 6개(R1~R6), BIZ 7개(B1 은 11-30 에 뺌)")
    void readsTypes() {
        List<TrapType> dev = TrapTypeService.types("DEV");
        assertThat(ids(dev)).containsExactly("R1", "R2", "R3", "R4", "R5", "R6");
        assertThat(dev.get(3).label()).isEqualTo("R4 적용 순서");
        assertThat(dev.get(0).description()).isNotBlank();
        List<TrapType> biz = TrapTypeService.types("BIZ");
        assertThat(biz).hasSize(7);
        assertThat(ids(biz)).doesNotContain("B1");
        assertThat(ids(biz)).allMatch(i -> i.startsWith("B"));
    }

    @Test
    @DisplayName("기록이 없으면 유형을 번호 순으로 고르게 돌리고, count 가 유형 수보다 많으면 처음부터 다시 돈다")
    void evenWhenNoHistory() {
        List<TrapType> dev = TrapTypeService.types("DEV");
        assertThat(ids(TrapTypeService.assign(dev, Map.of(), 4))).containsExactly("R1", "R2", "R3", "R4");
        assertThat(ids(TrapTypeService.assign(dev, Map.of(), 8))).containsExactly("R1", "R2", "R3", "R4", "R5", "R6", "R1", "R2");
        assertThat(TrapTypeService.assign(dev, Map.of(), 0)).isEmpty();
    }

    @Test
    @DisplayName("기록이 5개 이상인 유형은 AI 단독 풀이를 놓친 비율이 높은 것부터, 기록이 적은 유형은 그 뒤에 기록 적은 순으로")
    void missRateFirst() {
        List<TrapType> dev = TrapTypeService.types("DEV");
        Map<String, SoloRecord> history = Map.of(
                "R2", new SoloRecord(4, 1),
                "R4", new SoloRecord(1, 4),
                "R5", new SoloRecord(5, 5),
                "R1", new SoloRecord(2, 1),
                "R3", new SoloRecord(0, 1));
        assertThat(ids(TrapTypeService.assign(dev, history, 6))).containsExactly("R2", "R5", "R4", "R6", "R3", "R1");
        assertThat(ids(TrapTypeService.assign(dev, history, 2))).containsExactly("R2", "R5");
    }

    @Test
    @DisplayName("놓침 비율이 같으면 번호 순")
    void tieBreaksByNumber() {
        List<TrapType> dev = TrapTypeService.types("DEV");
        Map<String, SoloRecord> history = Map.of("R3", new SoloRecord(3, 2), "R1", new SoloRecord(3, 2));
        assertThat(ids(TrapTypeService.assign(dev, history, 2))).containsExactly("R1", "R3");
    }

    @Test
    @DisplayName("최근에 쓴 유형은 순위를 지킨 채 맨 뒤로: 1개씩 만들어도 같은 유형이 연달아 나오지 않는다")
    void recentTypesGoLast() {
        List<TrapType> dev = TrapTypeService.types("DEV");
        Map<String, SoloRecord> history = Map.of("R2", new SoloRecord(5, 0), "R5", new SoloRecord(4, 1));
        assertThat(ids(TrapTypeService.assign(dev, history, Set.of("R2"), 1))).containsExactly("R5");
        assertThat(ids(TrapTypeService.assign(dev, history, Set.of("R2", "R5"), 6))).containsExactly("R1", "R3", "R4", "R6", "R2", "R5");
    }

    @Test
    @DisplayName("최근 유형은 같은 직군의 최근 작업(실패 포함)만 본다")
    void recentTypesReadSameTrackJobs() {
        TaskGenJobRepository jobs = mock(TaskGenJobRepository.class);
        Instant now = Instant.parse("2026-12-02T01:00:00Z");
        when(jobs.findTop30ByOrderByCreatedAtDesc()).thenReturn(List.of(
                job("1", "{\"track\":\"BIZ\",\"trap\":\"[B7 경계 포함 여부] 기준\"}", now),
                job("2", "{\"track\":\"DEV\",\"trap\":\"[R2 업무 기준 시간대·마감] 메모\"}", now),
                job("3", "{\"track\":\"BIZ\",\"trap\":\"[B3 집계 기준] 기준\"}", now),
                job("4", "{\"track\":\"BIZ\",\"trap\":\"[B7 경계 포함 여부] 기준\"}", now),
                job("5", "{\"track\":\"BIZ\",\"trap\":\"[B9 실적 정의] 기준\"}", now)));
        TrapTypeService s = new TrapTypeService(mock(TaskRepository.class), mock(GeneratedTaskRepository.class), jobs, new ObjectMapper());
        assertThat(s.recentTypes("BIZ")).containsExactly("B7", "B3");
        assertThat(s.recentTypes("DEV")).containsExactly("R2");
    }

    private static TaskGenJob job(String id, String form, Instant now) {
        return new TaskGenJob(id, null, "test", "NOW", null, form, 1L, now);
    }
}
