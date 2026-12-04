package com.pair.domain.clienterror;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.pair.global.config.ExamIntegrationTest;

import io.micrometer.core.instrument.MeterRegistry;

/** POST /api/client-errors: 로그인 없이 받고(204), 형식이 틀리면 막고(400), 지표가 올라가는지 */
class ClientErrorIntegrationTest extends ExamIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired MeterRegistry meters;

    private static String body(String kind, String message) {
        return "{\"kind\":\"" + kind + "\",\"message\":\"" + message + "\",\"stack\":\"Error: x\\n at a (b.js:1:1)\","
                + "\"page\":\"/exam/1\",\"script\":\"/assets/index-abc.js\",\"userAgent\":\"Chrome/130\"}";
    }

    @Test
    void acceptsAnErrorWithoutLoginAndCountsIt() throws Exception {
        double before = count("error");
        mvc.perform(post("/api/client-errors").contentType(MediaType.APPLICATION_JSON).content(body("error", "boom")))
                .andExpect(status().isNoContent());
        assertThat(count("error")).isEqualTo(before + 1);
    }

    @Test
    void rejectsMissingOrOversizedFieldsWithoutCounting() throws Exception {
        double before = count("error");
        mvc.perform(post("/api/client-errors").contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"error\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/client-errors").contentType(MediaType.APPLICATION_JSON).content(body("error", "x".repeat(501))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").exists());
        assertThat(count("error")).isEqualTo(before);
    }

    private double count(String kind) {
        var c = meters.find("pair_client_errors_total").tag("kind", kind).counter();
        return c == null ? 0 : c.count();
    }
}
