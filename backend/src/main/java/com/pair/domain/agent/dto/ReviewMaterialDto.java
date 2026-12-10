package com.pair.domain.agent.dto;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 검수 에이전트 도구가 읽는 글 모음: 경로 → 본문(경로 순). 응시자가 보는 파일과 과제 글(설명, 요구사항, 문항)을 가짜 파일로 담는다.
 * 저장된 과제(DB)와 생성 중인 초안이 같은 모양으로 만든다. PDF 는 쪽마다 "--- N쪽 ---" 줄을 두고 이어 붙인다
 */
public record ReviewMaterialDto(Map<String, String> files) {

    public ReviewMaterialDto {
        files = Collections.unmodifiableMap(new TreeMap<>(files));
    }

    public List<String> paths() {
        return List.copyOf(files.keySet());
    }

    public String text(String path) {
        return files.get(path);
    }
}
