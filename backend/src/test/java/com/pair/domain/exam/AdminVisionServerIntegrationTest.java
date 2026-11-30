package com.pair.domain.exam;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.security.HeaderCurrentUserResolver;

/**
 * 추론 서버 콘솔 API 의 권한. 테스트 설정에는 RunPod 키가 없어서 RunPod 를 부르지 않는다 (상태 OFF, 켜기는 503).
 * 상태 전이·끄기 경고·자동 끄기는 VisionServerServiceTest 가 확인한다.
 */
class AdminVisionServerIntegrationTest extends ExamIntegrationTest {

    @Autowired MockMvc mvc;

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String role, Long company) {
        b.header(HeaderCurrentUserResolver.USER_ID, 1).header(HeaderCurrentUserResolver.ROLE, role);
        return company == null ? b : b.header(HeaderCurrentUserResolver.COMPANY_ID, company);
    }

    @Test
    @DisplayName("ADMIN 이 아니면 상태·켜기·끄기 모두 403")
    void nonAdminForbidden() throws Exception {
        for (var who : new Object[][] {{"MANAGER", 701L}, {"PROCTOR", 701L}, {"USER", null}}) {
            String role = (String) who[0];
            Long company = (Long) who[1];
            mvc.perform(as(get("/api/admin/vision-server"), role, company)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/vision-server/start"), role, company)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/vision-server/stop"), role, company)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/vision-server/stop").param("force", "true"), role, company)).andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("로그인하지 않으면 401")
    void anonymous() throws Exception {
        mvc.perform(get("/api/admin/vision-server")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("ADMIN 은 상태를 본다 (RunPod 키 없음 → OFF, 계약의 모든 필드 포함), 끄기는 202, 켜기는 설정이 없어 503")
    void adminSeesStatus() throws Exception {
        mvc.perform(as(get("/api/admin/vision-server"), "ADMIN", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("OFF")).andExpect(jsonPath("$.errorReason").isEmpty())
                .andExpect(jsonPath("$.startedAt").isEmpty()).andExpect(jsonPath("$.uptimeSeconds").value(0))
                .andExpect(jsonPath("$.costPerHourUsd").isEmpty()).andExpect(jsonPath("$.costUsd").isEmpty())
                .andExpect(jsonPath("$.gpuName").isEmpty()).andExpect(jsonPath("$.activeParticipants").value(0))
                .andExpect(jsonPath("$.idleSince").isEmpty()).andExpect(jsonPath("$.autoStopAt").isEmpty());
        mvc.perform(as(post("/api/admin/vision-server/stop"), "ADMIN", null)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("OFF"));
        mvc.perform(as(post("/api/admin/vision-server/start"), "ADMIN", null)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RUNPOD_NOT_CONFIGURED"));
    }
}
