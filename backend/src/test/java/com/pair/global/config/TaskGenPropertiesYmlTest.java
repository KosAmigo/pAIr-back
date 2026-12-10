package com.pair.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/** application.yml 의 pair.taskgen 설정이 TaskGenProperties 로 읽히는지 확인한다(스프링 서버를 띄우지 않고 파일만 읽는다) */
class TaskGenPropertiesYmlTest {

    private static TaskGenProperties load() throws Exception {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        MutablePropertySources all = new MutablePropertySources();
        sources.forEach(all::addLast);
        return new Binder(ConfigurationPropertySources.from(all), new org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver(all)).bind("pair.taskgen", TaskGenProperties.class).get();
    }

    @Test
    @DisplayName("작업 최대 비용은 직군·시간별 상한 × 즉시/배치 배수이고, 개발 과제만 번역 허용치를 더한다. 시간이 없으면 60분")
    void maxJobCost() {
        var caps = java.util.Map.of("dev", 0.8, "biz-20", 0.6, "biz-40", 0.8, "biz-60", 1.0, "translate", 0.5);
        var p = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null, 0.5, null, null, caps);
        assertThat(p.maxJobCost(true, 60, false)).isCloseTo(1.3, org.assertj.core.data.Offset.offset(1e-9));
        var withDev60 = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null, 0.5, null, null,
                java.util.Map.of("dev", 0.8, "dev-60", 1.1, "translate", 0.5));
        assertThat(withDev60.costCap(true, 60)).isEqualTo(1.1);
        assertThat(withDev60.costCap(true, 40)).isEqualTo(0.8);
        assertThat(p.maxJobCost(true, 20, true)).isEqualTo(0.8 * 2 + 0.5);
        assertThat(p.maxJobCost(false, 20, false)).isEqualTo(0.6);
        assertThat(p.maxJobCost(false, 40, false)).isEqualTo(0.8);
        assertThat(p.maxJobCost(false, 60, true)).isEqualTo(2.0);
        assertThat(p.maxJobCost(false, null, false)).isEqualTo(1.0);
    }

    @Test
    @DisplayName("직군마다 단계 모델: DEV 는 sol 이 생성(필러 terra), 품질 게이트 sol·답 노출 2차 Sonnet, 필러 검사 Sonnet. BIZ 는 sol 이 생성(필러 terra), 품질 게이트 Sonnet·2차 Sonnet, 필러 검사 Sonnet. 결함을 모르는 글 단계(작성·문항 글)는 low, 나머지는 medium. BIZ 직접 풀이는 Sonnet")
    void stagesAndSolverFromYml() throws Exception {
        TaskGenProperties p = load();
        String sonnet = "claude-sonnet-5-5", sol = "gpt-6.2-sol", terra = "gpt-6.1-terra";
        Object[][] dev = {{"BLUEPRINT", sol}, {"WRITING", sol}, {"CODE", sol}, {"ANSWER", sol}, {"REVIEW", sol}, {"REVIEW2", sonnet},
                {"FILLER", terra}, {"FILLER_REVIEW", sonnet}};
        Object[][] biz = {{"BLUEPRINT", sol}, {"WRITING", sol}, {"QUESTIONS", sol}, {"ANSWER", sol}, {"REVIEW", sonnet}, {"REVIEW2", sonnet},
                {"FILLER", terra}, {"FILLER_REVIEW", sonnet}};
        for (Object[] r : dev) {
            assertThat(p.stage(true, (String) r[0]).model()).as("DEV " + r[0]).isEqualTo(r[1]);
            assertThat(p.stage(true, (String) r[0]).effort()).as("DEV " + r[0]).isEqualTo(r[0].equals("WRITING") || r[0].equals("FILLER") || r[0].equals("FILLER_REVIEW") ? "low" : "medium");
        }
        for (Object[] r : biz) {
            assertThat(p.stage(false, (String) r[0]).model()).as("BIZ " + r[0]).isEqualTo(r[1]);
            assertThat(p.stage(false, (String) r[0]).effort()).as("BIZ " + r[0]).isEqualTo(r[0].equals("WRITING") || r[0].equals("QUESTIONS") || r[0].equals("FILLER") || r[0].equals("FILLER_REVIEW") ? "low" : "medium");
        }
        assertThat(p.stage(true, "REVIEW").maxTokens()).isEqualTo(16000);
        assertThat(p.stage(false, "QUESTIONS").maxTokens()).isEqualTo(8000);
        assertThat(p.stage(true, "BLUEPRINT").maxTokens()).isEqualTo(48000);
        assertThat(p.stage(false, "BLUEPRINT").maxTokens()).isEqualTo(24000);
        assertThat(p.stage(true, "ANSWER").maxTokens()).isEqualTo(32000);
        assertThat(p.costCap()).isEqualTo(0.6);
        assertThat(p.costCap(true, 40)).isEqualTo(1.0); // 12-10: 개발 20, 40분 상한을 0.8 에서 1.0 으로
        assertThat(p.costCap(true, 60)).isEqualTo(1.0);
        assertThat(p.costCap(false, 20)).isEqualTo(0.6);
        assertThat(p.costCap(false, 40)).isEqualTo(0.8);
        assertThat(p.costCap(false, 60)).isEqualTo(1.0);
        assertThat(p.translationAllowance(20)).isEqualTo(0.7);
        assertThat(p.translationAllowance(40)).isEqualTo(0.9);
        assertThat(p.translationAllowance(60)).isEqualTo(1.2);
        assertThat(p.cost("gpt-6.2-sol", 1_000_000, 1_000_000)).isEqualTo(12.0);
        assertThat(p.solverModel()).isEqualTo(sonnet);
        assertThat(p.solverEffort()).isEqualTo("medium");
        assertThat(p.staged()).isTrue();
        assertThat(p.suggestModel()).isEqualTo("gpt-6-luna");
    }
}
