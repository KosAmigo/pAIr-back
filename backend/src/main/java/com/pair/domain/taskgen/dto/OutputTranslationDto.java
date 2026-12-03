package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 출력 비교형 과제 번역 모델의 답(구조화 출력): Java 원본의 클래스만 한 언어로 옮긴 것(Main 과 사례는 서버가 만든다).
 * files 는 시작 코드 클래스(src/…), solution 은 바뀐 src 파일 전체. 다른 풀이와 오답은 옮기지 않는다(사례가 세 언어 같아 Java 에서 한 번 검사한다)
 */
public record OutputTranslationDto(
        List<DevDraftDto.FileDraft> files,
        List<DevDraftDto.FileDraft> solution) {}
