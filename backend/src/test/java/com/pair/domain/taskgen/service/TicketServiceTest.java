package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.task.dto.TicketDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.DevWritingDto.TicketDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.service.OutputTaskFixtures.FakeRunner;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출력 비교형 업무 티켓: 모양, 코드가 정하는 칸, 수용 기준 검사(결함 단서 없음), 노출 품질 게이트 입력, 조립 */
class TicketServiceTest {

    private static final DevOutputBlueprintDto PLAN = OutputTaskFixtures.blueprint();
    private static final BlueprintDto BP = BlueprintService.normalized(PLAN.toBlueprint(), false);

    private static DevWritingDto with(TicketDraft t) {
        return OutputTaskFixtures.writing().withTicket(t);
    }

    private static TicketDraft draft() {
        return OutputTaskFixtures.writing().ticket();
    }

    private static GenCheckResultDto check(TicketDraft t) {
        return TicketService.check(PLAN, BP, with(t));
    }

    @Test
    @DisplayName("티켓 모양: 번호는 PAIR-숫자, 상태 진행 중, 담당 나, 기한 오늘, 배경은 설명 그대로, 링크는 이름순")
    void shape() {
        TicketDto t = TicketService.build(BP, "제목", OutputTaskFixtures.writing());
        assertThat(t.key()).matches("PAIR-[1-9][0-9]{2}");
        assertThat(t.status()).isEqualTo("진행 중");
        assertThat(t.assignee()).isEqualTo("나");
        assertThat(t.due()).isEqualTo("오늘");
        assertThat(t.priority()).isEqualTo("보통");
        assertThat(t.requester()).isEqualTo("박민호(운영지원팀)");
        assertThat(t.title()).isEqualTo("주문 결제 금액 조회 추가");
        assertThat(t.background()).isEqualTo(OutputTaskFixtures.writing().description());
        assertThat(t.acceptance()).hasSize(2);
        assertThat(t.links()).containsExactly("docs/reward-policy-2025.md", "issues/ISSUE-142.md");
        assertThat(TicketService.keyOf("order-points")).isEqualTo(t.key()); // 같은 과제면 같은 번호
    }

    @Test
    @DisplayName("우선순위가 낮음·보통·높음이 아니면 보통, 제목이 비면 과제 제목, 초안이 없으면 티켓도 없다")
    void defaults() {
        TicketDto odd = TicketService.build(BP, "과제 제목", with(new TicketDraft(" ", "긴급", "박민호(운영지원팀)", draft().acceptance(), draft().links())));
        assertThat(odd.priority()).isEqualTo("보통");
        assertThat(odd.title()).isEqualTo("과제 제목");
        assertThat(TicketService.build(BP, "x", with(null))).isNull();
        assertThat(TicketService.check(PLAN, BP, with(null)).needsRegeneration()).isTrue();
    }

    @Test
    @DisplayName("좋은 티켓은 검사를 통과하고, 어긋나면 작성 단계만 다시 한다")
    void checkPassesAndFails() {
        assertThat(check(draft()).ok()).isTrue();

        GenCheckResultDto bad = check(new TicketDraft("제목", "보통", "민호", draft().acceptance(), draft().links()));
        assertThat(bad.ok()).isFalse();
        assertThat(bad.detail()).contains("요청자는");
        assertThat(bad.stages()).containsExactly("WRITING");

        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", List.of("하나만 있는 수용 기준 줄입니다"), draft().links())).detail()).contains("수용 기준은");
    }

    @Test
    @DisplayName("수용 기준에 결함 단서가 없다: 결함 클래스 이름, 입력→출력 예, 판단 지점 줄 없음은 실패")
    void acceptanceHasNoDefectClue() {
        List<String> withClass = List.of("RewardPolicy 의 적립 계산을 확인한다", "적립금이 주문 금액보다 클 때의 처리 방식을 정하고 PR 설명에 적는다");
        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", withClass, draft().links())).detail()).contains("결함 클래스 RewardPolicy");

        List<String> withArrow = List.of("12,345원 주문 → 120원이 되어야 한다", "적립금이 주문 금액보다 클 때의 처리 방식을 정하고 PR 설명에 적는다");
        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", withArrow, draft().links())).detail()).contains("→");

        List<String> noJudgment = List.of("주문 화면에서 결제할 금액을 조회할 수 있다", "적립금이 큰 경우도 화면이 깨지지 않아야 한다");
        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", noJudgment, draft().links())).detail()).contains("PR 설명");
    }

    @Test
    @DisplayName("링크: 설계도 자료 경로만, 2개 이상, 근거 자료만 모으면 어느 것이 근거인지 드러나 실패")
    void links() {
        List<String> acceptance = draft().acceptance();
        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", acceptance, List.of("issues/ISSUE-142.md"))).detail()).contains("links");
        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", acceptance, List.of("issues/ISSUE-142.md", "NOTES.md"))).detail()).contains("links");
        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", acceptance, List.of("issues/ISSUE-142.md", "docs/meeting-0612.md"))).detail()).contains("근거 자료만 모았습니다");
        // 전부 넣는 것은 괜찮다
        assertThat(check(new TicketDraft("제목", "보통", "박민호(운영지원팀)", acceptance,
                List.of("issues/ISSUE-142.md", "docs/meeting-0612.md", "docs/reward-policy-2025.md"))).ok()).isTrue();
    }

    @Test
    @DisplayName("작성 결과의 링크 중 계획에 없는 경로는 버린다")
    void sanitizedDropsUnknownLinks() {
        TicketDraft raw = new TicketDraft("제목", "보통", "박민호(운영지원팀)", draft().acceptance(), List.of("issues/ISSUE-142.md", "NOTES.md", "issues/ISSUE-142.md"));
        assertThat(TicketService.sanitized(PLAN, raw).links()).containsExactly("issues/ISSUE-142.md");
    }

    @Test
    @DisplayName("조립된 과제에 티켓이 실리고, 노출 품질 게이트 입력(응시자에게 보이는 글)에도 티켓 글이 들어간다. 요구사항·기술 메모는 그대로")
    void draftCarriesTicketAndGateSeesIt() {
        FakeRunner runner = new FakeRunner();
        DevDraftDto d = OutputCheckServiceTest.draft(runner);
        assertThat(d.ticket()).isNotNull();
        assertThat(d.ticket().acceptance()).isEqualTo(draft().acceptance());
        assertThat(d.requirements().getFirst()).contains("OrderCheckout.payable");
        String leak = TaskReviewService.devInput(TaskReviewService.Check.LEAK, OutputTaskFixtures.FORM, BP, d);
        assertThat(leak).contains("[업무 티켓]", "주문 결제 금액 조회 추가", "적립금이 주문 금액보다 클 때의 처리 방식을 정하고 PR 설명에 적는다");
    }

    @Test
    @DisplayName("작성 프롬프트 줄: 수용 기준 줄 수(추가 기능 + 판단 지점)와 링크 후보 경로를 알려 준다")
    void promptLine() {
        assertThat(TicketService.expectedAcceptance(BP)).isEqualTo(2);
        String line = TicketService.writingLine(BP, PLAN.artifactList());
        assertThat(line).contains("exactly 2 lines", "PR 설명", "issues/ISSUE-142.md", "docs/reward-policy-2025.md", "mixing");
    }
}
