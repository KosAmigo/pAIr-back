package com.pair.domain.taskgen.service;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.springframework.stereotype.Service;

/**
 * 과제 생성이 문서 날짜, 프롬프트에 쓰는 기준 연도. 예전에는 연도를 코드에 박아 두어 해가 바뀌면 생성물의 날짜가 과거가 됐다.
 * 문서 날짜 보정 도구가 정적 메서드라 Clock 을 직접 받을 수 없어서, 앱이 뜰 때 주입된 Clock 을 여기에 한 번 넣는다(테스트는 use 로 고정).
 */
@Service
public final class GenYearService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static volatile Clock clock = Clock.system(ZONE);

    public GenYearService(Clock injected) {
        use(injected);
    }

    static void use(Clock fixed) {
        clock = fixed;
    }

    /** 기준 연도(한국 시간 기준 오늘의 해) */
    static int year() {
        return ZonedDateTime.now(clock).withZoneSameInstant(ZONE).getYear();
    }

    static String yearText() {
        return String.valueOf(year());
    }
}
