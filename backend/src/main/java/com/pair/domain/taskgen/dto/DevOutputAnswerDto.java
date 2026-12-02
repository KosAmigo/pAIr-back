package com.pair.domain.taskgen.dto;

import java.util.List;

/** 출력 비교형 4단계(DEV) 정답 쪽: 정답, 다른 풀이, 오답(모두 클래스 파일만), 정답 설명. 테스트는 쓰지 않는다 */
public record DevOutputAnswerDto(
        String answer,
        List<DevDraftDto.FileDraft> solution,
        List<DevDraftDto.AltSolution> altSolutions,
        List<DevDraftDto.WrongFix> wrongFixes) {}
