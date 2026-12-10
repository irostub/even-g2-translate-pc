package me.nirobase.g2translate;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** LLM_MODEL 을 비우면 model 필드를 보내지 않고, 응답의 model 이름을 표시에 쓴다. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class LlmNoModelTest {
    private static final String PC = "Bearer test-pc-token";
    private static final FakeLlmServer LLM = new FakeLlmServer();

    @DynamicPropertySource
    static void llm(DynamicPropertyRegistry r) {
        r.add("g2t.llm.base-url", LLM::baseUrl);
        r.add("g2t.llm.model", () -> "");
    }

    @AfterAll
    static void stop() {
        LLM.stop();
    }

    @Autowired MockMvc mvc;

    @Test
    void 모델_이름_없이_요청하고_응답의_모델_이름을_쓴다() throws Exception {
        mvc.perform(post("/api/translate").header("Authorization", PC)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"hello world\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.model").value("fake-served-model"));
        assertThat(LLM.lastRequest.get()).doesNotContain("\"model\"");
        mvc.perform(get("/api/status").header("Authorization", PC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.llm.model").value("fake-served-model"));
    }
}
