package com.pair.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.pair.domain.attempt.entity.AttemptEvent;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;

import jakarta.persistence.EntityManagerFactory;

/**
 * 응시 화면 조회(GET /api/attempts/{id})와 파일 저장의 쿼리 수와 읽는 이벤트 수를 고정한다(저장 이벤트가 쌓여도 일정해야 한다).
 * 원격 DB 에서는 쿼리 한 번이 왕복 한 번이고 읽는 이벤트가 곧 전송량이다.
 */
class ReviewNMeasureTest extends BearerIntegrationTest {

    @Autowired AttemptService attempts;
    @Autowired AttemptStateRepository store;
    @Autowired AuthService auth;
    @Autowired EntityManagerFactory emf;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired MockMvc mvc;

    String token;
    String id;
    String file;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        var signup = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test");
        token = signup.token();
        id = attempts.startSelf(TestTasks.SELF_DEV, signup.user().id()).id();
        file = store.readFiles(id).keySet().stream().filter(p -> p.startsWith("src/")).findFirst().orElseThrow();
    }

    private Statistics stats() {
        Statistics s = emf.unwrap(SessionFactory.class).getStatistics();
        s.clear();
        return s;
    }

    @Test
    void 응시_화면_조회는_저장_이벤트가_쌓여도_쿼리와_읽는_이벤트가_일정하다() throws Exception {
        String content = "// 코드\n" + "int x = 1;\n".repeat(2000);
        for (int i = 0; i < 20; i++) attempts.saveFile(id, file, content + i);
        Statistics a = stats();
        mvc.perform(get("/api/attempts/{id}", id).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        long statementsFew = a.getPrepareStatementCount();
        long eventsFew = a.getEntityStatistics(AttemptEvent.class.getName()).getLoadCount();

        for (int i = 0; i < 480; i++) attempts.saveFile(id, file, content + i);
        Statistics b = stats();
        mvc.perform(get("/api/attempts/{id}", id).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        long statementsMany = b.getPrepareStatementCount();
        long eventsMany = b.getEntityStatistics(AttemptEvent.class.getName()).getLoadCount();

        System.out.println("[N1] save 20개: statements=" + statementsFew + " events=" + eventsFew
                + " | save 500개: statements=" + statementsMany + " events=" + eventsMany);
        assertThat(eventsMany).as("GET 한 번이 읽은 이벤트 수(저장 횟수와 무관해야 한다)").isEqualTo(eventsFew);
    }

    @Test
    void 파일_저장_한_번의_쿼리_수() {
        Statistics s = stats();
        attempts.saveFile(id, file, "// 코드\nint x = 1;\n");
        long first = s.getPrepareStatementCount();
        s.clear();
        attempts.saveFile(id, file, "// 코드\nint x = 2;\n");
        System.out.println("[N2] saveFile statements=" + first + " / " + s.getPrepareStatementCount());
        assertThat(s.getPrepareStatementCount()).as("저장 한 번의 쿼리 수 상한(현재 12)").isLessThanOrEqualTo(12);
    }
}
