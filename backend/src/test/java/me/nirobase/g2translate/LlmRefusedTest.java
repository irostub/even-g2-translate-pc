package me.nirobase.g2translate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** LM Studio 가 꺼진 경우(연결 거부). */
@SpringBootTest(properties = "g2t.llm.base-url=http://127.0.0.1:1")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class LlmRefusedTest {
    private static final String PC = "Bearer test-pc-token";
    @Autowired MockMvc mvc;

    @Test
    void 연결이_거부되면_503_번역_서버_꺼짐이고_상태는_reachable_false() throws Exception {
        mvc.perform(post("/api/translate").header("Authorization", PC)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"hello\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("llm_unavailable"))
                .andExpect(jsonPath("$.error").value("번역 서버 꺼짐"));
        mvc.perform(get("/api/status").header("Authorization", PC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.llm.configured").value(true))
                .andExpect(jsonPath("$.llm.reachable").value(false))
                .andExpect(jsonPath("$.llm.error").exists());
    }
}
