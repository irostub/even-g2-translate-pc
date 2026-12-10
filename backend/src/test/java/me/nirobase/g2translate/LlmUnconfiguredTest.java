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

/** LLM_BASE_URL 이 비어 있는 경우. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class LlmUnconfiguredTest {
    private static final String PC = "Bearer test-pc-token";
    @Autowired MockMvc mvc;

    @Test
    void 주소가_없으면_503이고_상태는_configured_false() throws Exception {
        mvc.perform(post("/api/translate").header("Authorization", PC)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"hello\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("llm_unavailable"));
        mvc.perform(get("/api/status").header("Authorization", PC))
                .andExpect(jsonPath("$.llm.configured").value(false))
                .andExpect(jsonPath("$.llm.reachable").value(false));
    }
}
