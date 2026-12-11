package com.pair.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.exception.AttemptStateException;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptActiveTimeService;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.infra.sandbox.CodeRunner;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 오래된 응시 상태를 쥔 쪽이 나중에 저장해도 제출한 상태가 풀이 중으로 돌아가지 않는다.
 * 스레드 경합을 기다리지 않고, "먼저 읽어 둠, 다른 쪽이 제출, 읽어 둔 값으로 저장" 순서를 그대로 만든다.
 */
class AttemptStateRaceTest extends BearerIntegrationTest {

    @Autowired AttemptService attempts;
    @Autowired AttemptActiveTimeService activeTime;
    @Autowired AttemptStateRepository store;
    @Autowired AttemptRepository records;
    @Autowired AuthService auth;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired TransactionTemplate tx;

    String id;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        var signup = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test");
        id = attempts.startSelf(TestTasks.SELF_DEV, signup.user().id()).id();
    }

    @Test
    void 실행하는_동안_제출해도_첫_유효_기록이_제출_상태를_풀이_중으로_되돌리지_않는다() {
        String src = store.readFiles(id).keySet().stream().filter(k -> k.startsWith("src/") && k.endsWith(".java")).findFirst().orElseThrow();
        store.writeWorkspaceFile(id, src, "class Changed {}");
        // 샌드박스를 기다리는 사이에 응시자가 제출한다
        when(runner.run(any())).thenAnswer(i -> {
            attempts.submit(id);
            return new CodeRunner.RunResult(true, List.of(), 1, 0, List.of(), List.of(), 1);
        });

        attempts.run(id);

        AttemptStateDto after = store.load(id);
        assertThat(after.status()).isEqualTo(AttemptStateDto.Status.FOLLOWUP);
        assertThat(after.submittedAt()).isNotNull();
        assertThat(after.firstValidAt()).isNotNull();
    }

    @Test
    void 풀이_시간_기록이_오래된_상태로_제출을_되돌리지_않는다() {
        tx.executeWithoutResult(s -> {
            records.findById(Long.valueOf(id)).orElseThrow(); // 풀이 중인 행을 먼저 읽어 둔다
            submitInOtherTransaction();
            activeTime.touch(Long.parseLong(id));
        });

        Attempt row = records.findById(Long.valueOf(id)).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(AttemptStateDto.Status.FOLLOWUP);
        assertThat(row.getSubmittedAt()).isNotNull();
    }

    @Test
    void 같은_응시를_오래된_상태로_다시_제출하면_거절하고_제출_기록은_한_번만_남는다() {
        tx.executeWithoutResult(s -> {
            records.findById(Long.valueOf(id)).orElseThrow(); // 두 번째 요청이 풀이 중으로 읽는 순간
            submitInOtherTransaction();
            assertThatThrownBy(() -> attempts.submit(id)).isInstanceOf(AttemptStateException.class);
        });

        assertThat(store.events(id)).filteredOn(e -> "submit".equals(e.path("type").asText())).hasSize(1);
        assertThat(store.load(id).status()).isEqualTo(AttemptStateDto.Status.FOLLOWUP);
    }

    @Test
    void 이미_제출한_응시를_다시_제출하면_거절한다() {
        attempts.submit(id);
        assertThatThrownBy(() -> attempts.submit(id)).isInstanceOf(AttemptStateException.class);
        assertThat(store.events(id)).filteredOn(e -> "submit".equals(e.path("type").asText())).hasSize(1);
    }

    /** 다른 요청 스레드가 같은 응시를 제출해 커밋한 것과 같다 */
    private void submitInOtherTransaction() {
        CompletableFuture.runAsync(() -> attempts.submit(id)).join();
    }
}
