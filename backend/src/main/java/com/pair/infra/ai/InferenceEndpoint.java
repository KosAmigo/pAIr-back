package com.pair.infra.ai;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.pair.global.config.VisionProperties;

/**
 * 추론 서버 주소. RunPod Pod 를 새로 만들면 프록시 주소가 바뀌므로, 추론 서버가 켜질 때 서명한 요청으로 자기 주소를 알린다
 * (POST /internal/vision/register). 등록된 주소가 설정값(pair.vision.inference-url)보다 우선한다.
 * 주소는 서버 메모리에만 있다: 백엔드가 다시 시작하면 추론 서버가 다음 주기(기본 60초)에 다시 알린다.
 * 다른 곳으로 사진이 새지 않도록 RunPod 프록시 주소 형태(https://&lt;pod id&gt;-&lt;port&gt;.proxy.runpod.net)만 받고,
 * 다시 알리지 않으면 {@link #REGISTRATION_TTL} 뒤에 만료되어 설정값으로 돌아간다(잘못 등록된 주소가 계속 남지 않게).
 */
@Component
public class InferenceEndpoint {

    private static final Logger log = LoggerFactory.getLogger(InferenceEndpoint.class);
    static final Pattern RUNPOD_PROXY = Pattern.compile("^https://[a-z0-9]{6,40}-[0-9]{2,5}\\.proxy\\.runpod\\.net$");
    /** 추론 서버 재등록 주기(60초)의 3배. 이 시간 동안 다시 알리지 않으면 등록을 버린다 */
    static final Duration REGISTRATION_TTL = Duration.ofSeconds(180);

    private record Registration(String url, Instant at) { }

    private final VisionProperties props;
    private final boolean registrationEnabled;
    private final Clock clock;
    private final AtomicReference<Registration> registered = new AtomicReference<>();

    public InferenceEndpoint(VisionProperties props,
                             @Value("${pair.vision.inference-registration:false}") boolean registrationEnabled,
                             Clock clock) {
        this.props = props;
        this.registrationEnabled = registrationEnabled;
        this.clock = clock;
    }

    public boolean registrationEnabled() {
        return registrationEnabled;
    }

    /** 지금 쓸 주소 (끝의 / 제거). 유효한 등록이 없고 설정값도 없으면 빈 문자열 */
    public String baseUrl() {
        String current = activeUrl();
        String base = current.isEmpty() ? props.inferenceUrl() : current;
        return base.replaceAll("/+$", "");
    }

    /**
     * 주소 등록(만료 시간도 새로 시작). 쓰는 주소가 바뀌었으면 true.
     *
     * @throws IllegalStateException 등록 기능이 꺼져 있을 때
     * @throws IllegalArgumentException RunPod 프록시 주소 형태가 아닐 때 (기존 주소 유지)
     */
    public boolean register(String url) {
        if (!registrationEnabled) throw new IllegalStateException("추론 서버 주소 등록이 꺼져 있습니다.");
        if (url == null || !RUNPOD_PROXY.matcher(url).matches()) {
            throw new IllegalArgumentException("RunPod 프록시 주소가 아닙니다.");
        }
        String previous = activeUrl();
        registered.set(new Registration(url, clock.instant()));
        boolean changed = !url.equals(previous);
        if (changed) log.info("추론 서버 주소 등록: {} (이전: {})", url, previous.isEmpty() ? "설정값" : previous);
        return changed;
    }

    /** 추론 서버가 알려 준 유효한 등록 주소 (없거나 만료되면 빈 문자열). 설정값은 포함하지 않는다 */
    public String registeredUrl() {
        return activeUrl();
    }

    private String activeUrl() {
        Registration current = registered.get();
        if (current == null) return "";
        if (Duration.between(current.at(), clock.instant()).compareTo(REGISTRATION_TTL) > 0) {
            if (registered.compareAndSet(current, null)) {
                log.warn("추론 서버 주소 등록 만료({}초 동안 다시 알리지 않음): {}", REGISTRATION_TTL.toSeconds(), current.url());
            }
            return "";
        }
        return current.url();
    }
}
