package com.pair.domain.scoring.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.attempt.dto.ChatTurnStateDto;

/**
 * 조사 도구가 읽는 응시 기록 한 벌(읽기만 한다). 실제 채점과 평가 재생이 같은 모양으로 만든다.
 * files 는 최종 제출 파일, originalFiles 는 과제 시작 파일(개발만, 수정 여부와 diff 용), materials 는 비개발 제공 자료(경로 → 글),
 * facts 는 코드가 센 사실, runResult 는 최종 제출의 숨은 사례 실행 결과(없으면 null), questions 와 answers 는 후속 질문과 답
 */
public record SplitMaterialDto(String attemptId, boolean dev, Instant startedAt, List<ChatTurnStateDto> turns, List<JsonNode> events,
        Map<String, String> files, Map<String, String> originalFiles, Map<String, String> materials, String facts, String runResult,
        List<String> questions, List<String> answers) {}
