package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 번역 모델의 답(구조화 출력): Java 원본의 코드 부분을 한 언어로 옮긴 것.
 * files 는 시작 코드(src/…)와 공개 테스트(test/…), hiddenTests·solution 은 원본과 같은 경로 규칙(test/…, src/…),
 * altSolutions·wrongFixes 는 원본과 같은 순서·같은 개수(바뀐 src 파일 전체 내용)
 */
public record TranslationDto(
        List<DevDraftDto.FileDraft> files,
        List<DevDraftDto.FileDraft> hiddenTests,
        List<DevDraftDto.FileDraft> solution,
        List<DevDraftDto.AltSolution> altSolutions,
        List<DevDraftDto.WrongFix> wrongFixes) {}
