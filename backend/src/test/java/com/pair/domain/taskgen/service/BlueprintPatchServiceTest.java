package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintPatchDto;
import com.pair.domain.taskgen.dto.BlueprintPatchDto.Change;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 설계도 부분 수정: 바꿀 칸 목록을 이전 설계도에 덮는다 */
class BlueprintPatchServiceTest {

    private static final DevOutputBlueprintDto BASE = OutputTaskFixtures.blueprint();

    private static DevOutputBlueprintDto apply(Change... changes) {
        return BlueprintPatchService.apply(BASE, new BlueprintPatchDto(List.of(changes)), DevOutputBlueprintDto.class);
    }

    @Test
    void 칸_하나와_목록_원소의_칸을_바꾸고_나머지는_그대로_둔다() {
        var out = apply(new Change("title", "set", "\"새 제목\""), new Change("cases[2].targetsFlaw", "set", "false"));
        assertThat(out.title()).isEqualTo("새 제목");
        assertThat(out.plans().get(2).targetsFlaw()).isFalse();
        assertThat(out.plans().get(2).name()).isEqualTo(BASE.plans().get(2).name());
        assertThat(out.flaws()).isEqualTo(BASE.flaws());
        assertThat(out.commandList()).isEqualTo(BASE.commandList());
    }

    @Test
    void 목록_끝에_더하고_원소를_뺀다() {
        int n = BASE.plans().size();
        var added = apply(new Change("cases[" + n + "]", "set", "{\"name\":\"optional_9\",\"situation\":\"POINTS\",\"expected\":\"0\",\"basis\":\"\",\"targetsFlaw\":false}"));
        assertThat(added.plans()).hasSize(n + 1);
        assertThat(added.plans().getLast().name()).isEqualTo("optional_9");

        var removed = apply(new Change("trapKeywords[0]", "remove", ""));
        assertThat(removed.trapKeywords()).hasSize(BASE.trapKeywords().size() - 1);
    }

    @Test
    void 잘못된_경로나_값이면_null_을_돌려_전체를_다시_받게_한다() {
        assertThat(apply(new Change("cases[99].name", "set", "\"x\""))).isNull();
        assertThat(apply(new Change("title", "set", "{not json"))).isNull();
        assertThat(apply(new Change("title.sub", "set", "1"))).isNull();
        assertThat(apply(new Change("title", "rename", "1"))).isNull();
        assertThat(BlueprintPatchService.apply(BASE, new BlueprintPatchDto(List.of()), DevOutputBlueprintDto.class)).isNull();
    }

    @Test
    void 입력은_원래_입력_뒤에_이전_설계도와_위반을_붙인다() {
        String in = BlueprintPatchService.input("USER", BASE, List.of("문제 A", "문제 B"));
        assertThat(in).startsWith("USER\n\n[설계도 부분 수정]").contains("[이전 설계도]\n{").endsWith("[고칠 문제]\n- 문제 A\n- 문제 B");
    }
}
