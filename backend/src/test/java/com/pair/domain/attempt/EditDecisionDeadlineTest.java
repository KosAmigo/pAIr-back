package com.pair.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptDeadlineService;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.error.CodedException;
import com.pair.global.security.InviteTokenService;

/** 시험이 끝난 뒤 AI 수정 제안을 적용하면 마감 오류로 막히고, 빈 파일이나 "적용함" 기록이 남지 않는다 */
class EditDecisionDeadlineTest extends BearerIntegrationTest {

    @Autowired AttemptService attempts;
    @Autowired AttemptRegistryService registry;
    @Autowired AttemptStateRepository store;
    @Autowired ExamSessionRepository sessions;
    @Autowired ExamParticipantRepository participants;
    @Autowired TaskRepository tasks;

    @Test
    void 시험이_끝난_뒤_새_파일_제안을_적용하면_마감_오류이고_파일도_기록도_남지_않는다() {
        TestTasks.seed(tasks);
        Instant now = Instant.now();
        ExamSession session = sessions.save(new ExamSession(41301L, "끝난 회차", now.minusSeconds(7200), now.minusSeconds(3600), true, List.of(3L), 1L, now.minusSeconds(7200)));
        ExamParticipant p = participants.save(new ExamParticipant(session, UUID.randomUUID() + "@example.com", "응시자",
                InviteTokenService.hash(InviteTokenService.next()), now.minusSeconds(7200)));
        String id = registry.save(Attempt.live(p.getId(), 3L, "test", now.minusSeconds(7200))).getId().toString();
        store.create(new AttemptStateDto(id, TestTasks.SELF_DEV, "openai", "test", now, now, now, null, AttemptStateDto.Status.SOLVING, List.of(), null, null),
                Map.of("src/A.java", "class A {}"));
        String reply = "새 파일을 만들어 보세요.\n```edit path=src/shop/Fresh.java\n<<<<<<< SEARCH\n=======\nclass Fresh {}\n>>>>>>> REPLACE\n```";
        store.appendTurn(id, new ChatTurnStateDto(1, "ai", now, reply, "openai", "test", null, 1L, 1L, 1L));
        Map<String, String> filesBefore = store.readFiles(id);

        assertThatThrownBy(() -> attempts.decideEdit(id, 1, 1, true)).isInstanceOf(CodedException.class)
                .extracting(e -> ((CodedException) e).code()).isEqualTo(AttemptDeadlineService.CODE);

        assertThat(store.readFiles(id)).isEqualTo(filesBefore);
        assertThat(store.events(id)).noneMatch(e -> "aiEdit".equals(e.path("type").asText()));
    }
}
