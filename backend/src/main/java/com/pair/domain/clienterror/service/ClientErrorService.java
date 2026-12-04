package com.pair.domain.clienterror.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.pair.domain.clienterror.dto.ClientErrorRequest;
import com.pair.global.error.TooManyRequestsException;
import com.pair.global.security.RateCounter;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 프런트(브라우저) 오류 수집. Sentry 같은 외부 서비스 대신 우리 서버가 직접 받는다: 오류 정보를 국외로 보내지 않고,
 * 이미 있는 로그(요청 ID)와 지표(pair_client_errors_total), Slack 경보로 바로 이어진다.
 * 로그인하지 않고도 부를 수 있어(오류는 로그인 전에도 난다) IP 당·전체 분당 횟수를 제한하고, 받은 값은 로그에 넣기 전에 정리한다:
 * 줄바꿈 제거(로그 위조 방지), 주소의 질의·조각 제거(초대 토큰 같은 비밀), 길이 제한. 사용자 식별 정보는 받지도 남기지도 않는다.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ClientErrorService {

    /** 한 IP 가 1분에 보낼 수 있는 오류 수. 프런트도 같은 오류는 한 번만, 한 화면에서 몇 개까지만 보낸다 */
    static final int PER_IP_PER_MINUTE = 30;
    /** 서비스 전체 분당 상한: 오류가 폭주해도 로그와 지표가 넘치지 않게 */
    static final int TOTAL_PER_MINUTE = 600;
    static final Set<String> KINDS = Set.of("error", "unhandledrejection", "react");
    static final int STACK_LINES = 6;
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern LINE_BREAKS = Pattern.compile("\\R");

    private final RateCounter counter;
    private final MeterRegistry meters;

    public void report(ClientErrorRequest r, String ip) {
        Map<String, Integer> limits = new LinkedHashMap<>();
        limits.put("clienterr:ip:" + ip, PER_IP_PER_MINUTE);
        limits.put("clienterr:all", TOTAL_PER_MINUTE);
        RateCounter.Result limit = counter.tryAcquire(limits, RateCounter.ONE_MINUTE);
        if (!limit.allowed()) throw new TooManyRequestsException(limit.maxWait());

        // 종류는 정해진 몇 가지만 지표 라벨로 쓴다(마음대로 보낸 값이 라벨 종류를 늘리지 못하게)
        String kind = KINDS.contains(r.kind()) ? r.kind() : "other";
        meters.counter("pair_client_errors_total", "kind", kind).increment();
        log.warn("프런트 오류 kind={} page={} script={} message={} ua={} stack={}", kind, path(r.page()), path(r.script()),
                oneLine(r.message(), 300), oneLine(r.userAgent(), 120), firstLines(r.stack(), STACK_LINES));
    }

    /** 주소에서 경로만: 호스트, 질의(?), 조각(#) 을 지운다. 비어 있으면 - */
    static String path(String url) {
        if (url == null || url.isBlank()) return "-";
        String s = url.strip();
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            int slash = s.indexOf('/', scheme + 3);
            s = slash < 0 ? "/" : s.substring(slash);
        }
        int cut = s.length();
        for (char c : new char[] {'?', '#'}) {
            int i = s.indexOf(c);
            if (i >= 0) cut = Math.min(cut, i);
        }
        return oneLine(s.substring(0, cut), 200);
    }

    /** 줄바꿈·탭·제어 문자를 공백으로 바꾸고 길이를 자른다(로그에 가짜 줄을 끼워 넣지 못하게) */
    static String oneLine(String s, int max) {
        if (s == null) return "-";
        String clean = CONTROL_CHARS.matcher(s).replaceAll(" ").strip();
        if (clean.isEmpty()) return "-";
        return clean.length() > max ? clean.substring(0, max) + "…" : clean;
    }

    /** 스택은 앞의 몇 줄만, 줄 사이는 " | " 로 이어 한 줄로 */
    static String firstLines(String stack, int lines) {
        if (stack == null || stack.isBlank()) return "-";
        String[] all = LINE_BREAKS.split(stack.strip());
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(lines, all.length); i++) {
            if (i > 0) out.append(" | ");
            out.append(oneLine(all[i], 200));
        }
        if (all.length > lines) out.append(" | …");
        return out.toString();
    }
}
