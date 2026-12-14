package com.pair.global.config;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Spring AI 표준 키 설정(spring.ai.openai.api-key, spring.ai.anthropic.api-key).
 * application.yml 에서 시스템 환경 변수(OPENAI_API_KEY, ANTHROPIC_API_KEY)를 가리킨다. 키 값은 파일에 쓰지 않는다.
 * 모델 서버로 나가는 HTTP 호출의 연결·응답 대기 시간(pair.ai-http.*)도 여기서 함께 읽는다.
 */
@Component
public class AiKeyProperties {

    private final String openai;
    private final String anthropic;
    private final Duration connectTimeout;
    private final Duration readTimeout;

    @Autowired
    public AiKeyProperties(@Value("${spring.ai.openai.api-key:}") String openai,
                  @Value("${spring.ai.anthropic.api-key:}") String anthropic,
                  @Value("${pair.ai-http.connect-timeout-seconds}") int connectTimeoutSeconds,
                  @Value("${pair.ai-http.read-timeout-seconds}") int readTimeoutSeconds) {
        this.openai = openai;
        this.anthropic = anthropic;
        this.connectTimeout = Duration.ofSeconds(connectTimeoutSeconds);
        this.readTimeout = Duration.ofSeconds(readTimeoutSeconds);
    }

    /** 키만 필요한 곳(시험)용. 시간 제한은 운영 기본값과 같다 */
    public AiKeyProperties(String openai, String anthropic) {
        this(openai, anthropic, 5, 180);
    }

    public String openai() {
        return openai;
    }

    public String anthropic() {
        return anthropic;
    }

    /** 모델 서버와 연결을 맺는 데 기다리는 최대 시간 */
    public Duration connectTimeout() {
        return connectTimeout;
    }

    /** 요청을 보낸 뒤 응답이 오기까지 기다리는 최대 시간 */
    public Duration readTimeout() {
        return readTimeout;
    }

    public boolean hasOpenai() {
        return openai != null && !openai.isBlank();
    }

    public boolean hasAnthropic() {
        return anthropic != null && !anthropic.isBlank();
    }
}
