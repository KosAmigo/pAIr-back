package com.pair.domain.agent.service;

import java.util.List;

import com.pair.domain.agent.dto.AgentToolDto;

/** 읽기 전용 도구 묶음. 정의가 허용한 도구만 모델에게 보인다 */
public interface AgentToolService {

    List<AgentToolDto> tools();
}
