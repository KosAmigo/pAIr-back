package com.pair.domain.agent.service;

import java.util.List;

import com.pair.domain.agent.dto.AgentToolDto;

/**
 * 도구 묶음 하나. 구현은 묶음마다 하나씩(AttemptToolService, TaskToolService, CalcToolService)이고 모두 읽기 전용이다.
 * AgentRunnerService 가 모든 묶음의 도구를 이름으로 모아 두고, 에이전트 정의가 허용한 것만 모델에게 보여 준다.
 * 나중에 MCP 로 바깥에 열 때는 이 목록을 감싸기만 하면 된다.
 */
public interface AgentToolService {

    List<AgentToolDto> tools();
}
