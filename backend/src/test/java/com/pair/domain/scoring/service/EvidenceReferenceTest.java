package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckVerdict;
import com.pair.infra.ai.Judge;

/** 판정 근거의 #T번호와 후속 Q번호가 실제 대화, 후속 질문에 없으면 그 근거를 무효로 본다 */
class EvidenceReferenceTest {

    record Stub(String name) implements Judge {
        public String model() {
            return name + "-model";
        }

        public <T> Result<T> judge(String system, String cachedPrefix, String user, Class<T> type) {
            throw new UnsupportedOperationException();
        }
    }

    private static final Judge A = new Stub("claude");
    private static final Check C4 = new Check("C4", "control", RubricService.Track.ALL, RubricService.Method.JUDGE, 2, "근거를 확인함", "기준");

    private static CheckVerdict v(String code, boolean violated, String... ev) {
        return new CheckVerdict(code, violated, 0, List.of(ev), "이유");
    }

    private static Map<Judge, Map<String, CheckVerdict>> one(CheckVerdict v) {
        return new java.util.LinkedHashMap<>(Map.of(A, new java.util.HashMap<>(Map.of(v.code(), v))));
    }

    @Test
    void 없는_턴만_근거로_든_판정은_NO_EVIDENCE가_된다() {
        var by = one(v("C4", true, "#T99"));
        int dropped = ScoringService.dropUnknownReferences(by, Set.of(1, 2, 3), 0);
        assertThat(dropped).isEqualTo(1);
        var r = ScoringService.combineAdditive(C4, by);
        assertThat(r.status()).isEqualTo("NO_EVIDENCE");
    }

    @Test
    void 일부만_없으면_있는_근거만_남기고_판정은_그대로다() {
        var by = one(v("C4", true, "#T02", "#T99", "후속 Q9", "Cart.java"));
        int dropped = ScoringService.dropUnknownReferences(by, Set.of(1, 2, 3), 2);
        assertThat(dropped).isZero();
        assertThat(by.get(A).get("C4").evidence()).containsExactly("#T02", "Cart.java");
        assertThat(ScoringService.combineAdditive(C4, by).status()).isEqualTo("AWARDED");
    }

    @Test
    void 후속_질문_번호는_실제_질문_수까지만_인정한다() {
        var ok = one(v("C4", true, "후속 Q2"));
        assertThat(ScoringService.dropUnknownReferences(ok, Set.of(), 2)).isZero();
        var bad = one(v("C4", true, "후속 Q3"));
        assertThat(ScoringService.dropUnknownReferences(bad, Set.of(), 2)).isEqualTo(1);
        var none = one(v("C4", true, "후속 Q1"));
        assertThat(ScoringService.dropUnknownReferences(none, Set.of(), 0)).isEqualTo(1);
    }

    @Test
    void 안_보였다는_판정과_파일_근거는_건드리지_않는다() {
        var passed = one(v("C4", false, "#T99"));
        assertThat(ScoringService.dropUnknownReferences(passed, Set.of(1), 0)).isZero();
        assertThat(passed.get(A).get("C4").evidence()).isEqualTo(List.of("#T99"));
        var file = one(v("C4", true, "src/Main.java"));
        assertThat(ScoringService.dropUnknownReferences(file, Set.of(1), 0)).isZero();
    }
}
