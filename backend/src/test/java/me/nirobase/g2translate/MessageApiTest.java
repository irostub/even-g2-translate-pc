package me.nirobase.g2translate;

import me.nirobase.g2translate.message.MessageStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(TestClockConfig.class)
class MessageApiTest {
    private static final String PC = "Bearer test-pc-token";
    private static final String GLASSES = "Bearer test-glasses-token";
    private static final AtomicLong WINDOW = new AtomicLong();

    @Autowired MockMvc mvc;
    @Autowired MutableClock clock;
    @Autowired MessageStore store;

    @BeforeEach
    void freshWindow() {
        store.clear();
        // 테스트마다 요청 제한 창이 새로 시작되게 시간을 옮긴다
        clock.set(Instant.parse("2026-12-10T00:00:00Z").plus(Duration.ofHours(WINDOW.incrementAndGet())));
    }

    private ResultActions send(String auth, String body) throws Exception {
        var req = post("/api/messages").contentType(MediaType.APPLICATION_JSON).content(body);
        if (auth != null) req.header("Authorization", auth);
        return mvc.perform(req);
    }

    private String json(String text) {
        return "{\"text\":\"" + text + "\"}";
    }

    @Test
    void 토큰이_없거나_틀리거나_다른_토큰이면_401() throws Exception {
        send(null, json("hi")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").exists());
        send("Bearer wrong", json("hi")).andExpect(status().isUnauthorized());
        send(GLASSES, json("hi")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/latest")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/latest").header("Authorization", PC)).andExpect(status().isUnauthorized());
    }

    @Test
    void 글자수_제한과_공백만_400_그리고_정상은_201() throws Exception {
        send(PC, json("   ")).andExpect(status().isBadRequest());
        send(PC, "{}").andExpect(status().isBadRequest());
        send(PC, json("a".repeat(5001))).andExpect(status().isBadRequest());
        send(PC, json("a".repeat(5000))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.delivered").value(0))
                .andExpect(jsonPath("$.id").exists());
        mvc.perform(get("/api/latest?limit=0").header("Authorization", GLASSES)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/latest?limit=21").header("Authorization", GLASSES)).andExpect(status().isBadRequest());
    }

    @Test
    void 최근_20개만_최신순으로_남는다() throws Exception {
        for (int i = 1; i <= 25; i++) {
            send(PC, json("m" + i)).andExpect(status().isCreated());
            clock.advance(Duration.ofSeconds(1));
        }
        mvc.perform(get("/api/latest").header("Authorization", GLASSES))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(20))
                .andExpect(jsonPath("$[0].text").value("m25"))
                .andExpect(jsonPath("$[19].text").value("m6"));
        mvc.perform(get("/api/latest?limit=1").header("Authorization", GLASSES))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void 요청_제한은_분당_30회_넘으면_429() throws Exception {
        for (int i = 0; i < 30; i++) {
            send(PC, json("x")).andExpect(status().isCreated());
        }
        send(PC, json("x")).andExpect(status().isTooManyRequests());
        clock.advance(Duration.ofMinutes(1));
        send(PC, json("x")).andExpect(status().isCreated());
    }

    @Test
    void 삼십분이_지나면_조회에서_사라진다() throws Exception {
        send(PC, json("old")).andExpect(status().isCreated());
        clock.advance(Duration.ofMinutes(29));
        send(PC, json("new")).andExpect(status().isCreated());
        mvc.perform(get("/api/latest").header("Authorization", GLASSES))
                .andExpect(jsonPath("$.length()").value(2));
        clock.advance(Duration.ofMinutes(2));
        mvc.perform(get("/api/latest").header("Authorization", GLASSES))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].text").value("new"));
    }

    @Test
    void 만료된_글은_조회_없이도_정리된다() throws Exception {
        send(PC, json("old")).andExpect(status().isCreated());
        clock.advance(Duration.ofMinutes(31));
        store.purgeExpired();
        org.assertj.core.api.Assertions.assertThat(store.size()).isZero();

        send(PC, json("a")).andExpect(status().isCreated());
        clock.advance(Duration.ofMinutes(31));
        send(PC, json("b")).andExpect(status().isCreated()); // add 도중에도 정리된다
        org.assertj.core.api.Assertions.assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void 깨진_JSON은_400이고_본문이_로그에_남지_않는다(CapturedOutput output) throws Exception {
        send(PC, "{\"text\":\"SECRET-broken").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid request"));
        org.assertj.core.api.Assertions.assertThat(output.getAll()).doesNotContain("SECRET-");
    }

    @Test
    void CORS_preflight는_허용된다() throws Exception {
        mvc.perform(options("/api/messages")
                        .header("Origin", "https://example.test")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isOk())
                .andExpect(header().exists("Access-Control-Allow-Origin"));
    }
}
