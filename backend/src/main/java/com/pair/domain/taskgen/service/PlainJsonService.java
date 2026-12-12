package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.ObjectMapper;

/** 설정을 바꾸지 않은 기본 JSON 읽기 도구(스레드 안전). 모델이 준 JSON 을 읽을 때 클래스마다 따로 만들지 않고 이것을 쓴다 */
final class PlainJsonService {

    private PlainJsonService() {}

    static final ObjectMapper MAPPER = new ObjectMapper();
}
