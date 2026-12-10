package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 저장된 채점 결과에서 판정이 갈린 사례를 뽑아 개수와 가중 투표 정답률을 낸다(AI 호출 없음, 비용 0).
 * PAIR_SPLIT_EVAL_DIR=평가 폴더(grader-eval)일 때만 돈다. 결과는 build/split-eval/cases.json, summary.md (커밋하지 않는다)
 */
@EnabledIfEnvironmentVariable(named = "PAIR_SPLIT_EVAL_DIR", matches = ".+")
class SplitEvalExtractTest {

    @Test
    @DisplayName("갈린 사례를 뽑아 cases.json 과 summary.md 를 쓴다")
    void extract() throws Exception {
        List<SplitEvalSupport.Case> all = SplitEvalSupport.cases(SplitEvalSupport.Config.fromEnv());
        Path out = Path.of("build", "split-eval").toAbsolutePath();
        Files.createDirectories(out);
        Files.writeString(out.resolve("cases.json"), SplitEvalSupport.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(all), StandardCharsets.UTF_8);
        String summary = SplitEvalSupport.summary(all);
        Files.writeString(out.resolve("summary.md"), summary, StandardCharsets.UTF_8);
        // 저장된 점수를 바꾸지 않고 다시 계산해 총점과 6기준이 3-1 기록과 맞는지 확인한다(채점 코드 재현 검증)
        var cfg = SplitEvalSupport.Config.fromEnv();
        var labels = SplitEvalSupport.labels(cfg.dir());
        List<SplitEvalCriteria.Unit> units = new java.util.ArrayList<>();
        int exact = 0;
        int within1 = 0;
        int files = 0;
        int[] agree = new int[2];
        for (Path f : SplitEvalSupport.resultFiles(cfg)) {
            var r = SplitEvalSupport.read(f);
            files++;
            int diff = Math.abs(SplitEvalCriteria.recompute(r, java.util.Map.of()) - r.path("total").asInt());
            if (diff == 0) exact++;
            if (diff <= 1) within1++;
            units.add(SplitEvalCriteria.unit(r, SplitEvalSupport.runNumber(f), java.util.Map.of()));
            int[] a = SplitEvalCriteria.agreement(r, labels.getOrDefault(r.path("attemptId").asText(), java.util.Map.of()), java.util.Map.of());
            agree[0] += a[0];
            agree[1] += a[1];
        }
        var c = SplitEvalCriteria.criteria(units, false);
        summary += "\n## 재현 검증 (갈린 체크를 바꾸지 않은 기존 점수)\n\n- 다시 계산한 총점이 저장값과 같은 결과 " + exact + "/" + files + ", 1점 이내 " + within1 + "/" + files
                + "\n- 순서 " + c.orderOk() + "/" + c.orderOf() + ", 점수대 " + c.rangeOk() + "/" + c.rangeOf() + ", P8 " + c.p8Ok() + "/" + c.p8Of() + ", P5<P6 " + c.p5Ok() + "/" + c.p5Of()
                + ", 흔들림 최대 " + c.maxSwing() + ", 판정 일치 " + agree[0] + "/" + agree[1] + String.format(" (%.1f%%)", 100.0 * agree[0] / Math.max(1, agree[1])) + "\n";
        Files.writeString(out.resolve("summary.md"), summary, StandardCharsets.UTF_8);
        System.out.println(summary);
        assertThat(all).isNotEmpty();
    }
}
