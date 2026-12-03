package com.pair.domain.attempt.dto;

import java.util.List;

/** cases: 실행할 사례 이름(sample_1, my_1 …). 없거나 null 이면 전부 실행 */
public record RunRequest(List<String> cases) {}
