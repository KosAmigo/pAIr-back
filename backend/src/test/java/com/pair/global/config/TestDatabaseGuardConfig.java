package com.pair.global.config;

import java.util.List;
import java.util.Locale;

import org.springframework.boot.context.event.ApplicationPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Profiles;

/**
 * 테스트가 운영 DB(RDS)에 붙으려 하면 컨텍스트가 뜨기 전에 바로 실패시킨다.
 * application.yml 의 기본 PAIR_DB_URL 이 운영 RDS 라서, 테스트 프로필이나 URL 덮어쓰기를 하나 빠뜨리면 테스트가 운영 DB 에 붙는다.
 * 허용: H2(메모리), localhost, 127.0.0.1, [::1], host.docker.internal. 그 밖의 주소는 막는다.
 * 일부러 원격 DB 를 읽는 실행(SampleExportLiveTest)은 환경 변수 PAIR_TEST_ALLOW_REMOTE_DB=true 로 허용한다.
 * 테스트 클래스패스(META-INF/spring.factories)에만 등록되어 있어 서버 실행에는 영향이 없다.
 */
public class TestDatabaseGuardConfig implements ApplicationListener<ApplicationPreparedEvent> {

    static final String ALLOW_ENV = "PAIR_TEST_ALLOW_REMOTE_DB";
    private static final String DB_LESS_PROFILE = "sandbox-server";
    private static final List<String> LOCAL_HOSTS = List.of("localhost", "127.0.0.1", "[::1]", "host.docker.internal");

    @Override
    public void onApplicationEvent(ApplicationPreparedEvent event) {
        var env = event.getApplicationContext().getEnvironment();
        // 샌드박스 서버는 DB 자동 설정을 빼고 뜬다(SandboxServerConfig). application.yml 의 기본 URL 이 보이지만 쓰지 않으므로 검사하지 않는다
        if (env.acceptsProfiles(Profiles.of(DB_LESS_PROFILE))) return;
        String url = env.getProperty("spring.datasource.url");
        check(url,"true".equalsIgnoreCase(System.getenv(ALLOW_ENV)));
    }

    /** url 이 비어 있으면(DB 를 안 쓰는 컨텍스트) 통과. 허용되지 않는 주소면 IllegalStateException */
    static void check(String url, boolean allowRemote) {
        if (url == null || url.isBlank() || allowRemote || isLocal(url)) return;
        throw new IllegalStateException("테스트가 로컬이 아닌 DB 에 붙으려 합니다(운영 RDS 일 수 있습니다): " + url
                + " 테스트는 H2(examtest 프로필)나 로컬 Docker PostgreSQL 만 씁니다. 일부러 원격 DB 를 읽으려면 환경 변수 " + ALLOW_ENV + "=true 를 설정하세요.");
    }

    static boolean isLocal(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        if (u.startsWith("jdbc:h2:")) return true;
        return LOCAL_HOSTS.stream().anyMatch(h -> u.contains("//" + h + ":") || u.contains("//" + h + "/") || u.endsWith("//" + h));
    }
}
