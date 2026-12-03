package com.pair.infra.sandbox;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 코드 실행 환경의 언어 버전(java, python, gpp)을 다룬다. 샌드박스 이미지의 /opt/versions.sh 가 낸 key=value 줄을 읽고,
 * 코드가 기대하는 버전({@code sandbox/expected-versions.properties}, Dockerfile 과 같은 값)과 비교한다.
 */
public final class RuntimeVersions {

    private static final String EXPECTED_RESOURCE = "/sandbox/expected-versions.properties";

    private RuntimeVersions() {}

    /** key=value 줄들을 읽는다. 값이 없는 줄은 건너뛴다 */
    public static Map<String, String> parse(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : text.split("\\R")) {
            int eq = line.indexOf('=');
            if (eq > 0 && eq < line.length() - 1) m.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
        }
        return m;
    }

    /** 이 서버 JVM 의 Java 버전. 서버 JVM 에서 도는 Java 테스트(LocalJvmRunner)가 쓴다 */
    public static Map<String, String> serverJvm() {
        return Map.of("java", Runtime.version().toString());
    }

    /** 운영 샌드박스가 가져야 할 버전(앞부분이 같으면 같은 것으로 본다): java=21, python=3.12, gpp=13 */
    public static Map<String, String> expected() {
        Properties p = new Properties();
        try (InputStream in = RuntimeVersions.class.getResourceAsStream(EXPECTED_RESOURCE)) {
            if (in == null) throw new IllegalStateException(EXPECTED_RESOURCE + " 가 없습니다.");
            p.load(in);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        Map<String, String> m = new LinkedHashMap<>();
        p.stringPropertyNames().stream().sorted().forEach(k -> m.put(k, p.getProperty(k).strip()));
        return m;
    }

    /** actual 이 expected 와 다른 항목의 설명. actual 에 없는 항목은 알 수 없는 것이라 건너뛴다 */
    public static List<String> differences(String where, Map<String, String> actual, Map<String, String> expected) {
        List<String> out = new ArrayList<>();
        expected.forEach((k, want) -> {
            String got = actual.get(k);
            if (got != null && !matches(got, want)) out.add(where + " " + k + "=" + got + " (기대 " + want + ")");
        });
        return out;
    }

    /** 21.0.13.1 은 21 과, 3.12.3 은 3.12 와 같다. 21 이 211 과 같지는 않다 */
    static boolean matches(String actual, String want) {
        return actual.equals(want) || actual.startsWith(want + ".") || actual.startsWith(want + "+");
    }
}
