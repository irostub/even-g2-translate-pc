package me.nirobase.g2translate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 스모크(컨텍스트가 뜬다) + /v3/api-docs 를 docs/openapi.json 에 쓴다(키 정렬, 들여쓰기 2칸, 끝에 줄바꿈).
 * CI는 테스트 뒤 git diff --exit-code docs/openapi.json 으로 커밋된 명세와 같은지 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class OpenApiSpecTest {
    @Autowired
    MockMvc mockMvc;

    @Test
    void 컨텍스트가_뜨고_API_명세를_docs_openapi_json에_쓴다() throws Exception {
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());

        String body = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonMapper mapper = JsonMapper.builder()
                .enable(SerializationFeature.INDENT_OUTPUT)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .build();
        String pretty = mapper.writeValueAsString(mapper.readValue(body, Object.class)) + "\n";

        Path target = Path.of("..", "docs", "openapi.json");
        Files.createDirectories(target.getParent());
        Files.writeString(target, pretty, StandardCharsets.UTF_8);

        assertThat(pretty).contains("/api/messages", "/api/latest", "/api/translate", "/api/status",
                "/api/pair/start", "/api/pair/claim");
    }
}
