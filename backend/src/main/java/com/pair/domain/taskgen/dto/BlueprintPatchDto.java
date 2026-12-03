package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 설계도 부분 수정 호출의 출력: 설계도 전체 대신 바꿀 칸만 낸다(BlueprintPatchService).
 * path = 칸 경로(title, cases[2].targetsFlaw, commandList.commands[1]), op = set(바꾸기, 목록 길이와 같은 번호면 끝에 더하기) / remove(목록 원소 빼기),
 * json = 새 값의 JSON 글(remove 면 빈 값)
 */
public record BlueprintPatchDto(List<Change> changes) {

    public record Change(String path, String op, String json) {}
}
