package com.pair.infra.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import com.pair.global.config.PairProperties;

/** 실제 샌드박스 이미지가 고정한 버전(Dockerfile)으로 뜨는지 본다. 이미지를 새로 빌드해야 한다. */
@Tag("slow")
@EnabledIf("com.pair.infra.sandbox.SandboxRunnerTest#dockerReady")
class SandboxVersionTest {

    @Test
    void imageHasTheExpectedVersions() {
        SandboxRunner runner = new SandboxRunner(new PairProperties(null, null, null, null, new PairProperties.Run(60), null, null));
        Map<String, String> v = runner.versions();
        assertTrue(RuntimeVersions.differences("이미지", v, RuntimeVersions.expected()).isEmpty(), "이미지를 sh docker/sandbox/build.sh 로 다시 빌드하세요: " + v);
        assertEquals(4, v.size(), v.toString());
    }
}
