package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TextIntegrityServiceTest {

    private static GenCheckResultDto check(String... texts) {
        Map<String, String> parts = new LinkedHashMap<>();
        for (int i = 0; i < texts.length; i++) parts.put("[작성] 글" + i + ":", texts[i]);
        return TextIntegrityService.check(parts);
    }

    @Test
    void 숫자_뒤에_ID가_붙은_글은_걸리고_원문이_상세에_들어간다() {
        var r = check("R-1001 회원은 10% 할인", "회원 할인율 입력 예시는 10R-1001", "0R-1002 도 같다");
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("회원 할인율 입력 예시는 10R-1001").contains("0R-1002");
        assertThat(r.stages()).containsExactly("WRITING");
    }

    @Test
    void 보이는_글에_단독_ID가_없어도_사례_입력에서_구한_접두어로_잡는다() {
        Set<String> known = TextIntegrityService.prefixesIn("{\"input\":\"member R-1001 10\"}");
        assertThat(known).containsExactly("R");
        Map<String, String> parts = Map.of("[작성]", "회원 할인율 입력 예시는 10R-1001.\n로그: 0R-1002");
        var r = TextIntegrityService.check(parts, known);
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("10R-1001").contains("0R-1002");
        assertThat(TextIntegrityService.check(parts).ok()).isTrue(); // 접두어를 모르면 보지 않는다
        assertThat(TextIntegrityService.check(Map.of("[작성]", "회원 R-1001 은 2026-10-01 에 10,000원"), known).ok()).isTrue();
    }

    @Test
    void 정상_문장은_걸리지_않는다() {
        assertThat(check("R-1001 회원", "2026-10-01 기준", "금액은 10,000원", "ㄱ자 배관과 ㄴ자 계단").ok()).isTrue();
        assertThat(check("10R-1001 이라고만 적힌 글").ok()).isTrue(); // 접두어를 모르면 ID 꼴은 보지 않는다
    }

    @Test
    void 자모와_반복과_라벨과_깨진_문자를_잡는다() {
        assertThat(check("회원 ㅏ 처리").detail()).contains("자모");
        assertThat(check("안녕ㅎ세요").detail()).contains("자모");
        assertThat(check("정말정말 좋아요 와아아아아 놀람").detail()).contains("4번 이상");
        assertThat(check("회원 등급 의 의 기준").detail()).contains("연이어");
        assertThat(check("[문제] 다음 글을 고치세요").detail()).contains("라벨");
        assertThat(check("(수정본) 회의록").detail()).contains("라벨");
        assertThat(check("[문제 수정 결과] 회의록").detail()).contains("라벨");
        assertThat(check("글자가 � 깨짐").detail()).contains("깨진 문자");
        assertThat(check("제어 \u0007 문자").detail()).contains("제어 문자");
    }

    @Test
    void 이_이상처럼_다른_낱말이_이어지면_반복이_아니다() {
        assertThat(check("이 이상 기준을 넘으면 그 그림은 제외").ok()).isTrue();
        assertThat(check("| 합계 | 합계 |\n---- ---- ----\n탭\t줄바꿈 정상").ok()).isTrue();
    }

    @Test
    void 걸린_글의_표시가_다시_돌릴_단계를_가른다() {
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[작성] 설명:", "정상");
        parts.put("[문항] ", "[지금 글] 문항");
        parts.put("[관련 적은 자료] 메모:", "좋아ㅋㅋ");
        var r = TextIntegrityService.check(parts);
        assertThat(r.stages()).containsExactlyInAnyOrder("QUESTIONS", "FILLER");
        assertThat(r.detail()).doesNotContain("[작성] 설명:");
    }
}
