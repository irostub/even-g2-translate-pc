package me.nirobase.g2translate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(TestClockConfig.class)
class PairApiTest {
    private static final String PC = "Bearer test-pc-token";
    private static final AtomicLong WINDOW = new AtomicLong();

    @Autowired MockMvc mvc;
    @Autowired MutableClock clock;
    @Autowired JsonMapper json;

    @BeforeEach
    void reset() {
        clock.set(Instant.parse("2026-12-10T00:00:00Z").plus(Duration.ofHours(WINDOW.incrementAndGet())));
    }

    private String start() throws Exception {
        String body = mvc.perform(post("/api/pair/start").header("Authorization", PC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.matchesPattern("\\d{6}")))
                .andExpect(jsonPath("$.expiresAt").exists())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("code").asString();
    }

    private ResultActions claim(String code, String ip) throws Exception {
        var req = post("/api/pair/claim").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}");
        if (ip != null) req.header("CF-Connecting-IP", ip);
        return mvc.perform(req);
    }

    private String wrongOf(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }

    @Test
    void start는_PC_토큰이_필요하다() throws Exception {
        mvc.perform(post("/api/pair/start")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/pair/start").header("Authorization", "Bearer test-glasses-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 코드로_안경_토큰을_받고_한_번만_쓸_수_있다(CapturedOutput output) throws Exception {
        String code = start();
        claim(code, "client-a1").andExpect(status().isOk())
                .andExpect(jsonPath("$.glassesToken").value("test-glasses-token"));
        claim(code, "client-a1").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_code"));
        assertThat(output.getAll()).doesNotContain(code + "\"").doesNotContain("test-glasses-token");
    }

    @Test
    void 새_코드를_만들면_이전_코드는_무효() throws Exception {
        String first = start();
        String second;
        do {
            second = start();
        } while (second.equals(first));
        claim(first, "client-a2").andExpect(status().isBadRequest());
        claim(second, "client-a2").andExpect(status().isOk());
    }

    @Test
    void 오_분_뒤에는_만료된다() throws Exception {
        String code = start();
        clock.advance(Duration.ofMinutes(4));
        claim("000000", "client-a3"); // 만료 직전에도 코드는 살아 있다(틀린 시도 1회)
        clock.advance(Duration.ofMinutes(1));
        claim(code, "client-a3").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_code"));
    }

    @Test
    void 틀린_시도가_5회면_맞는_코드도_무효() throws Exception {
        String code = start();
        for (int i = 0; i < 5; i++) {
            claim(wrongOf(code), "client-a4").andExpect(status().isBadRequest());
        }
        claim(code, "client-a4").andExpect(status().isBadRequest());
    }

    @Test
    void IP당_분당_10회를_넘으면_429() throws Exception {
        for (int i = 0; i < 10; i++) {
            claim("999999", "client-b").andExpect(status().isBadRequest());
        }
        claim("999999", "client-b").andExpect(status().isTooManyRequests());
        claim("999999", "client-c").andExpect(status().isBadRequest()); // 다른 IP는 영향 없음
        clock.advance(Duration.ofMinutes(1));
        claim("999999", "client-b").andExpect(status().isBadRequest());
    }
}
