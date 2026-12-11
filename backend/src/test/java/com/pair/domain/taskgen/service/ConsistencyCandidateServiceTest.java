package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.pair.domain.agent.dto.ReviewMaterialDto;

class ConsistencyCandidateServiceTest {

    private static ReviewMaterialDto material() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("task/description.md", "정산 마감일은 2026-10-23 입니다.\n환불 한도는 1,500,000원입니다.");
        files.put("docs/policy.md", "환불 한도는 1,500,300원입니다.\n정산 마감일은 2026-10-26 입니다.\n담당 인원은 12명입니다.");
        files.put("data/rows.csv", "id,amount\nA1,1000\nA2,2000\n");
        return new ReviewMaterialDto(files);
    }

    @Test
    @DisplayName("같은 대상을 말하는데 값이 다른 숫자와 날짜를 쌍으로 묶고, 값이 같거나 서로 다른 CSV 행은 묶지 않는다")
    void pairsSameSubjectWithDifferentValues() {
        var pairs = ConsistencyCandidateService.pairs(material());
        assertThat(pairs).extracting(p -> p.a().canon().compareTo(p.b().canon()) < 0 ? p.a().canon() + "|" + p.b().canon() : p.b().canon() + "|" + p.a().canon())
                .contains("1500000|1500300", "2026-10-23|2026-10-26");
        assertThat(pairs).noneMatch(p -> p.a().path().equals("data/rows.csv") && p.b().path().equals("data/rows.csv"));
        assertThat(ConsistencyCandidateService.section(material())).contains("[Candidate pairs]", "docs/policy.md:1|");
    }

    @Test
    @DisplayName("맞춤법(S1)은 일관성 지적이 아니라 맞춤법으로 가른다")
    void spellingIsNotConsistency() {
        assertThat(new com.pair.domain.taskgen.dto.ReviewResultDto.Violation("S1", "q", "l", "f").isSpelling()).isTrue();
        assertThat(new com.pair.domain.taskgen.dto.ReviewResultDto.Violation("C2", "q", "l", "f").isSpelling()).isFalse();
    }

    @Test
    @DisplayName("비개발은 앞뒤 글을 넓게 주고, 같은 대상을 가리키는 쌍을 표시한다. 개발은 그대로 짧다")
    void wideWindowAndLikelySubjectForBiz() {
        String filler = "회의 안내와 일정 조율을 위한 일반 문장이 이어집니다. ".repeat(6);
        Map<String, String> files = new LinkedHashMap<>();
        files.put("docs/minutes.pdf", filler + "봄 소풍 행사 장소는 한강공원으로 정했고 행사일은 2026-10-09 입니다. 이후 후속 논의가 있었습니다.");
        files.put("docs/ledger.pdf", filler + "봄 소풍 행사 정산 내역에서 행사일은 2026-10-18 로 적혀 있습니다. 담당자는 별도로 확인합니다.");
        var material = new ReviewMaterialDto(files);
        String wide = ConsistencyCandidateService.section(material, true);
        assertThat(wide).contains("[LIKELY SAME SUBJECT");
        assertThat(wide).contains("한강공원");
        assertThat(ConsistencyCandidateService.section(material, false)).doesNotContain("LIKELY");
        assertThat(ConsistencyCandidateService.tokens(material, true).getFirst().lineText().length())
                .isGreaterThan(ConsistencyCandidateService.tokens(material, false).getFirst().lineText().length());
    }

    @Test
    @DisplayName("후보가 없으면 없다고 적는다")
    void noneFound() {
        assertThat(ConsistencyCandidateService.section(new ReviewMaterialDto(Map.of("task/description.md", "본문")))).contains("(none found");
    }

    /** 평가 세트의 심은 사본에서 바꾼 값이 후보 쌍에 들어오는지 본다(AI 호출 0, 비용 0) */
    @Test
    @Tag("slow")
    @EnabledIfEnvironmentVariable(named = "PAIR_CANDIDATE_RECALL", matches = "1")
    void candidateRecallOnPlantedSet() throws Exception {
        Path goldDir = Path.of(System.getenv().getOrDefault("PAIR_GOLD_DIR", "")).toAbsolutePath().normalize();
        String track = System.getenv().getOrDefault("PAIR_EVAL_TRACK", "DEV");
        int tasks = 0, planted = 0, found = 0, foundUncapped = 0;
        long chars = 0;
        int pairsTotal = 0;
        for (var t : GateEvalSupport.loadGold(goldDir.resolve("gold-final.json"))) {
            if (!t.track().equals(track) || !t.kind().equals("clean")) continue;
            var loaded = GateEvalSupport.loadTask(t.path());
            tasks++;
            for (int variant = 0; variant < 2; variant++) {
                var p = PlantedContradictionSupport.plant(loaded, variant);
                if (p.isEmpty()) continue;
                planted++;
                var material = PlantedContradictionSupport.material(p.get().loaded());
                boolean wide = !track.equals("DEV");
                var all = ConsistencyCandidateService.pairs(material, 100000, wide);
                if (all.stream().anyMatch(x -> x.a().raw().contains(p.get().spot().changed()) || x.b().raw().contains(p.get().spot().changed()))) foundUncapped++;
                var pairs = ConsistencyCandidateService.pairs(material, wide ? ConsistencyCandidateService.WIDE_PAIRS : ConsistencyCandidateService.MAX_PAIRS, wide);
                pairsTotal += pairs.size();
                String section = ConsistencyCandidateService.section(material, wide);
                chars += section.length();
                if (System.getenv("PAIR_RECALL_SHOW") != null) {
                    int at = section.indexOf(p.get().spot().changed());
                    System.out.println("[candidate-recall] " + t.path().getFileName() + " changed=" + p.get().spot().changed() + " rank="
                            + (at < 0 ? -1 : section.substring(0, at).split("\n\\d+\\. ").length - 1) + " section=" + (at < 0 ? "-" : section.substring(Math.max(0, at - 60), Math.min(section.length(), at + 500)).replace("\n", " / ")));
                }
                String changed = p.get().spot().changed();
                String orig = p.get().spot().original();
                boolean hit = pairs.stream().anyMatch(x -> (x.a().raw().contains(changed) || x.b().raw().contains(changed))
                        && (x.a().raw().contains(orig) || x.b().raw().contains(orig)));
                boolean hitAny = hit || pairs.stream().anyMatch(x -> x.a().raw().contains(changed) || x.b().raw().contains(changed));
                if (hitAny) found++;
                else System.out.println("[candidate-recall] miss " + t.path().getFileName() + " " + p.get().spot());
            }
        }
        System.out.println("[candidate-recall] " + track + " tasks=" + tasks + " planted=" + planted + " found=" + found + " foundUncapped=" + foundUncapped + " avgPairs=" + (planted == 0 ? 0 : pairsTotal / planted)
                + " avgChars=" + (planted == 0 ? 0 : chars / planted));
        assertThat(planted).isPositive();
    }
}
