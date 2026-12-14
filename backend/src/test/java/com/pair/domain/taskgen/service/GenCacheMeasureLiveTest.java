package com.pair.domain.taskgen.service;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;

/**
 * 과제 생성 캐시 실측(비용 발생): 20분짜리 개발 1개, 비개발 1개를 실제 API 로 만들고 단계마다 입력, 캐시 읽기, 캐시 쓰기, 걸린 시간을 남긴다.
 * 환경 변수 PAIR_CACHE_MEASURE_GEN=1 일 때만 돈다. 운영 DB 에는 쓰지 않는다(examtest 의 H2). 결과는 build/gen-cache-measure.json.
 */
@SpringBootTest
@ActiveProfiles("examtest")
@EnabledIfEnvironmentVariable(named = "PAIR_CACHE_MEASURE_GEN", matches = "1")
@Tag("slow")
class GenCacheMeasureLiveTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        // 개발 과제(출력 비교형)는 코드를 Docker 샌드박스에서 돌린다
        r.add("pair.run.mode", () -> "docker");
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired DevTaskGeneratorService generator;
    @Autowired BizTaskGeneratorService bizGenerator;
    @Autowired GeneratedTaskRepository writer;
    @Autowired ObjectMapper json;

    @Test
    void devTwice() throws Exception {
        // 같은 종류 과제를 연달아 둘 만든다: 첫째는 앞 작업이 데운 캐시가 없고(차가움), 둘째는 첫째가 남긴 공통 앞부분을 읽는다(데워짐)
        one("dev-1", generator.generate(new TaskGenRequest("DEV", "쿠폰 할인 계산", "쿠폰 두 장을 겹쳐 쓰면 할인이 중복 적용됨", "SELF", 20).validated(), 1L, s -> {}));
        one("dev-2", generator.generate(new TaskGenRequest("DEV", "재고 차감 순서", "같은 상품을 두 주문이 동시에 차감하면 재고가 음수가 됨", "SELF", 20).validated(), 1L, s -> {}));
    }

    @Test
    void bizTwice() throws Exception {
        one("biz-1", bizGenerator.generate(new TaskGenRequest("BIZ", "저가 요금제 출시 여부", "설문의 전환 의향을 실제 전환율로 보정하지 않음", "SELF", 20).validated(), 1L, s -> {}));
        one("biz-2", bizGenerator.generate(new TaskGenRequest("BIZ", "배송비 정책 변경", "무료 배송 기준을 올린 달의 매출만 보고 효과를 판단함", "SELF", 20).validated(), 1L, s -> {}));
    }

    private void one(String name, TaskGeneratorService.Outcome o) throws Exception {
        JsonNode report = json.readTree(writer.report(o.taskCode()));
        Files.createDirectories(Path.of("build"));
        Files.writeString(Path.of("build", "gen-cache-measure-" + name + ".json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        System.out.println("[gen-cache] " + name + " 통과=" + o.passed() + " 시도=" + o.attempts() + " code=" + o.taskCode());
    }
}
