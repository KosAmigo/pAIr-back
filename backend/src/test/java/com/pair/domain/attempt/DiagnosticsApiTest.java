package com.pair.domain.attempt;

import com.pair.global.config.BearerIntegrationTest;

import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.infra.sandbox.CodeRunner;

/** 오류 밑줄 API: 저장 전 내용을 덮어 분석하고, 저장·기록은 건드리지 않으며, 남의 응시는 막는다 */
class DiagnosticsApiTest extends BearerIntegrationTest {

    @Autowired AttemptService attempts;
    @Autowired AttemptStateRepository store;
    @Autowired AuthService auth;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    String token;
    String devId;
    String javaFile;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        var signup = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test");
        token = signup.token();
        devId = attempts.startSelf(TestTasks.SELF_DEV, signup.user().id()).id();
        javaFile = store.readFiles(devId).keySet().stream().filter(p -> p.startsWith("src/") && p.endsWith(".java")).findFirst().orElseThrow();
    }

    private org.springframework.test.web.servlet.ResultActions diagnose(String id, String bearer, java.util.Map<String, String> files) throws Exception {
        return mvc.perform(post("/api/attempts/{id}/diagnostics", id).header("Authorization", "Bearer " + bearer)
                .contentType("application/json").content(json.writeValueAsString(java.util.Map.of("files", files))));
    }

    @Test
    void 저장_전_내용을_덮어_분석하고_저장은_하지_않는다() throws Exception {
        String saved = store.readFiles(devId).get(javaFile);
        diagnose(devId, token, java.util.Map.of()).andExpect(status().isOk()).andExpect(jsonPath("$.diagnostics").isArray());

        String broken = saved + "\nclass Broken { int x = \"문자\"; }\n";
        diagnose(devId, token, java.util.Map.of(javaFile, broken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.diagnostics[0].file").value(javaFile))
                .andExpect(jsonPath("$.diagnostics[0].severity").value("error"));

        assertThat(store.readFiles(devId).get(javaFile)).isEqualTo(saved);
    }

    @Test
    void 없는_파일이나_작업_폴더_밖_경로의_덮어쓰기는_무시한다() throws Exception {
        diagnose(devId, token, java.util.Map.of("src/New.java", "class New { int x = \"s\"; }", "../evil/E.java", "class E { int x = \"s\"; }"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.diagnostics[?(@.file=='src/New.java')]").isEmpty())
                .andExpect(jsonPath("$.diagnostics[?(@.file=='../evil/E.java')]").isEmpty());
    }

    @Test
    void 남의_응시는_막는다() throws Exception {
        String other = AuthTestSupport.signup(auth, mail, "남", UUID.randomUUID() + "@pair.test").token();
        diagnose(devId, other, java.util.Map.of()).andExpect(status().is4xxClientError());
    }

    @Test
    void C_플러스플러스_파일이면_샌드박스_검사로_가고_못_돌리면_204로_답한다() throws Exception {
        var error = new CodeRunner.CompileDiagnostic("src/main.cpp", 3, 5, "error", "expected ';'");
        when(runner.check(any())).thenReturn(new CodeRunner.BuildResult(false, List.of(), List.of(error), 10));
        diagnose(devId, token, java.util.Map.of("src/main.cpp", "int main() {}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.diagnostics[0].message").value("expected ';'"))
                .andExpect(jsonPath("$.diagnostics[0].line").value(3));

        // 샌드박스 서버가 바쁘거나 닿지 않으면 5xx 가 아니라 본문 없는 204: 화면은 이전 밑줄을 둔다
        when(runner.check(any())).thenThrow(new IllegalStateException("샌드박스 서버에 연결하지 못했습니다"));
        diagnose(devId, token, java.util.Map.of("src/main.cpp", "int main() {}")).andExpect(status().isNoContent());
    }

    @Test
    void 파이썬_파일도_샌드박스_검사로_간다() throws Exception {
        var error = new CodeRunner.CompileDiagnostic("src/main.py", 1, 1, "error", "name 'asd' is not defined");
        when(runner.check(any())).thenReturn(new CodeRunner.BuildResult(false, List.of(), List.of(error), 10));
        diagnose(devId, token, java.util.Map.of("src/main.py", "asd"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.diagnostics[0].message").value("name 'asd' is not defined"));
    }

    @Test
    void C_플러스플러스_검사는_분당_횟수를_넘으면_429로_거절한다() throws Exception {
        when(runner.check(any())).thenReturn(new CodeRunner.BuildResult(true, List.of(), List.of(), 10));
        for (int i = 0; i < 20; i++) diagnose(devId, token, java.util.Map.of("src/main.cpp", "int main() {}")).andExpect(status().isOk());
        diagnose(devId, token, java.util.Map.of("src/main.cpp", "int main() {}")).andExpect(status().isTooManyRequests());
        // 빌드·실행 횟수와는 따로 센다: 검사 한도를 다 써도 빌드는 된다
        when(runner.build(any())).thenReturn(new CodeRunner.BuildResult(true, List.of(), List.of(), 10));
        assertThat(attempts.build(devId).compiled()).isTrue();
    }

    private org.springframework.test.web.servlet.ResultActions cursor(String endpoint, String id, String bearer, String path, int offset) throws Exception {
        return mvc.perform(post("/api/attempts/{id}/" + endpoint, id).header("Authorization", "Bearer " + bearer)
                .contentType("application/json")
                .content(json.writeValueAsString(java.util.Map.of("files", java.util.Map.of(path, SAMPLE), "path", path, "offset", offset))));
    }

    private static final String SAMPLE = "package shop;\npublic class Sample {\n    int total(int a) { return a; }\n    void run(Sample s) {\n        s.\n        int v = s.total(1);\n    }\n}\n";

    @Test
    void 자동_완성은_저장_전_내용_기준으로_멤버를_돌려준다() throws Exception {
        cursor("complete", devId, token, javaFile, SAMPLE.indexOf("s.\n") + 2)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.name=='total')].kind").value(org.hamcrest.Matchers.hasItem("method")))
                .andExpect(jsonPath("$.items[?(@.name=='total')].hasParams").value(org.hamcrest.Matchers.hasItem(true)));
        // 식 뒤의 점이 아니면 빈 목록
        cursor("complete", devId, token, javaFile, 3).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void 정의로_이동은_작업_파일_안의_선언_위치를_돌려주고_없으면_null() throws Exception {
        cursor("definition", devId, token, javaFile, SAMPLE.indexOf("s.total") + 3)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.definition.file").value(javaFile))
                .andExpect(jsonPath("$.definition.line").value(3))
                .andExpect(jsonPath("$.definition.name").value("total"));
        cursor("definition", devId, token, javaFile, 2).andExpect(status().isOk()).andExpect(jsonPath("$.definition").doesNotExist());
    }

    @Test
    void 자동_완성과_정의는_남의_응시를_막는다() throws Exception {
        String other = AuthTestSupport.signup(auth, mail, "남", UUID.randomUUID() + "@pair.test").token();
        cursor("complete", devId, other, javaFile, 5).andExpect(status().is4xxClientError());
        cursor("definition", devId, other, javaFile, 5).andExpect(status().is4xxClientError());
    }
}
