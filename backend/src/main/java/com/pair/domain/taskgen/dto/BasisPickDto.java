package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 출력 비교형 근거 고르기 단계의 모델 출력: 사례마다 설계도 사실 목록에서 고른 사실 번호(1부터). 문장은 쓰지 않는다(번호만 받아 코드가 글에 있는 문장을 그대로 붙인다, M4).
 * calc 는 고른 사실로 기대 출력이 나오는 계산 한 줄(고르는 쪽이 스스로 확인하게 하는 칸이고 저장하지 않는다).
 * edgeUnstated 는 사례 입력이 한도와 같은 값이나 0 값을 쓰고 그 포함 여부가 출력을 정하는데 고른 사실이 그 결과를 말하지 않으면 true(없으면 false로 본다)
 */
public record BasisPickDto(List<Item> cases) {

    public record Item(String name, List<Integer> facts, String calc, Boolean edgeUnstated) {

        public Item(String name, List<Integer> facts, String calc) {
            this(name, facts, calc, null);
        }
    }
}
