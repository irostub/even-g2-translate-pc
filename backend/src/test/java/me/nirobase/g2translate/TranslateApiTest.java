package me.nirobase.g2translate;

import me.nirobase.g2translate.message.MessageStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 가짜 OpenAI 호환 서버로 번역·상태 API 를 확인한다. LLM 시간 제한은 1초로 줄여 둔다. */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(TestClockConfig.class)
class TranslateApiTest {
    private static final String PC = "Bearer test-pc-token";
    private static final AtomicLong WINDOW = new AtomicLong();
    private static final FakeLlmServer LLM = new FakeLlmServer();

    @DynamicPropertySource
    static void llm(DynamicPropertyRegistry r) {
        r.add("g2t.llm.base-url", LLM::baseUrl);
        r.add("g2t.llm.model", () -> "fake-model");
        r.add("g2t.llm.timeout", () -> "1s");
        r.add("g2t.llm.api-key", () -> "fake-llm-key");
    }

    @AfterAll
    static void stop() {
        LLM.stop();
    }

    @LocalServerPort int port;
    @Autowired MockMvc mvc;
    @Autowired MutableClock clock;
    @Autowired MessageStore store;

    @BeforeEach
    void reset() {
        LLM.reset();
        store.clear();
        clock.set(Instant.parse("2026-12-10T00:00:00Z").plus(Duration.ofHours(WINDOW.incrementAndGet())));
    }

    private ResultActions translate(String auth, String text) throws Exception {
        var req = post("/api/translate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"" + text + "\"}");
        if (auth != null) req.header("Authorization", auth);
        return mvc.perform(req);
    }

    @Test
    void 구조화_JSON_응답을_번역_결과로_돌려주고_latest에_넣는다() throws Exception {
        translate(PC, "Hello there").andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceLang").value("en"))
                .andExpect(jsonPath("$.original").value("Hello there"))
                .andExpect(jsonPath("$.translated").value("안녕하세요"))
                .andExpect(jsonPath("$.model").value("fake-model"))
                .andExpect(jsonPath("$.ms").isNumber())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.at").exists());
        assertThat(LLM.lastAuthorization.get()).isEqualTo("Bearer fake-llm-key");
        String sent = LLM.lastRequest.get();
        assertThat(sent).contains("json_schema").contains("\"strict\":true").contains("/no_think")
                .contains("\"temperature\":0.1").contains("fake-model");
        mvc.perform(get("/api/latest").header("Authorization", "Bearer test-glasses-token"))
                .andExpect(jsonPath("$[0].type").value("translation"))
                .andExpect(jsonPath("$[0].text").value("안녕하세요"))
                .andExpect(jsonPath("$[0].translated").value("안녕하세요"))
                .andExpect(jsonPath("$[0].sourceLang").value("en"))
                .andExpect(jsonPath("$[0].ms").isNumber());
    }

    @Test
    void think_블록과_코드펜스가_섞여도_파싱하고_JSON이_아니면_첫줄_언어코드_규칙을_쓴다() throws Exception {
        LLM.content = "<think>\n생각 {\"sourceLang\":\"xx\"}\n</think>\n```json\n"
                + "{\"sourceLang\":\"JA\",\"translated\":\"안녕\"}\n```";
        translate(PC, "konnichiwa").andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceLang").value("ja"))
                .andExpect(jsonPath("$.translated").value("안녕"));

        LLM.content = "<think>x</think>zh\n你好 번역";
        translate(PC, "nihao").andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceLang").value("zh"))
                .andExpect(jsonPath("$.translated").value("你好 번역"));

        LLM.content = "그냥 번역문만 있고 언어 코드가 없음";
        translate(PC, "nihao").andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("llm_bad_response"));
    }

    @Test
    void 인증과_길이_검사() throws Exception {
        translate(null, "hi").andExpect(status().isUnauthorized());
        translate("Bearer test-glasses-token", "hi").andExpect(status().isUnauthorized());
        translate(PC, "   ").andExpect(status().isBadRequest());
        translate(PC, "a".repeat(5001)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/status")).andExpect(status().isUnauthorized());
    }

    @Test
    void 한국어_원문은_LLM_없이_그대로_돌려준다() throws Exception {
        LLM.status = 500; // 호출되면 실패하도록
        translate(PC, "이미 한국어로 쓴 글입니다 OK").andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceLang").value("ko"))
                .andExpect(jsonPath("$.translated").value("이미 한국어로 쓴 글입니다 OK"));
        assertThat(LLM.lastRequest.get()).isNull();
    }

    @Test
    void 한국어와_일본어가_섞인_입력은_LLM으로_보낸다() throws Exception {
        LLM.content = "{\"sourceLang\":\"mixed\",\"translated\":\"오늘은 날씨가 좋아요\"}";
        translate(PC, "오늘은 정말 天気がいい です").andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceLang").value("mixed"))
                .andExpect(jsonPath("$.translated").value("오늘은 날씨가 좋아요"));
        assertThat(LLM.requests).hasSize(1);
    }

    @Test
    void 결과에_가나가_남으면_교정_메시지와_함께_한_번_다시_묻고_둘째_결과를_쓴다(CapturedOutput output) throws Exception {
        LLM.queue.add("{\"sourceLang\":\"mixed\",\"translated\":\"내일은 あした 회의입니다\"}");
        LLM.queue.add("{\"sourceLang\":\"mixed\",\"translated\":\"내일은 회의입니다\"}");
        translate(PC, "明日はmeetingです").andExpect(status().isOk())
                .andExpect(jsonPath("$.translated").value("내일은 회의입니다"));
        assertThat(LLM.requests).hasSize(2);
        assertThat(LLM.requests.get(0)).doesNotContain("still contained");
        assertThat(LLM.requests.get(1)).contains("Your previous output still contained non-Korean text")
                .contains("\"role\":\"assistant\"").contains("내일은 あした 회의입니다");
        assertThat(output.getAll()).contains("retry=1");
    }

    @Test
    void 한국어가_아닌_원문을_ko라고_하면_답장으로_보고_다시_번역시킨다() throws Exception {
        LLM.queue.add("{\"sourceLang\":\"ko\",\"translated\":\"가나다 라마바\"}");
        LLM.queue.add("{\"sourceLang\":\"en\",\"translated\":\"사아자 차카타\"}");
        translate(PC, "alpha beta gamma").andExpect(status().isOk())
                .andExpect(jsonPath("$.translated").value("사아자 차카타"));
        assertThat(LLM.requests).hasSize(2);
        assertThat(LLM.requests.get(0)).contains("<source>").contains("alpha beta gamma").contains("</source>");
        assertThat(LLM.requests.get(1)).contains("replied to the source text");
    }

    @Test
    void 재시도도_실패하면_비한국어가_적은_쪽을_돌려주고_오류로_만들지_않는다() throws Exception {
        LLM.queue.add("{\"sourceLang\":\"ja\",\"translated\":\"これは あした 회의\"}");
        LLM.queue.add("{\"sourceLang\":\"ja\",\"translated\":\"내일은 あした 회의\"}");
        translate(PC, "明日の会議").andExpect(status().isOk())
                .andExpect(jsonPath("$.translated").value("내일은 あした 회의"));
        assertThat(LLM.requests).hasSize(2);

        LLM.reset();
        LLM.queue.add("{\"sourceLang\":\"ja\",\"translated\":\"내일은 あした 회의\"}");
        LLM.queue.add("{\"sourceLang\":\"ja\",\"translated\":\"これは あした 会議です\"}");
        translate(PC, "明日の会議").andExpect(status().isOk())
                .andExpect(jsonPath("$.translated").value("내일은 あした 회의"));

        LLM.reset();
        LLM.queue.add("{\"sourceLang\":\"ja\",\"translated\":\"내일은 あした 회의\"}");
        LLM.queue.add("깨진 응답");
        translate(PC, "明日の会議").andExpect(status().isOk())
                .andExpect(jsonPath("$.translated").value("내일은 あした 회의"));
    }

    @Test
    void 한국어로_잘_번역되면_재시도하지_않는다() throws Exception {
        translate(PC, "Hello there").andExpect(status().isOk());
        assertThat(LLM.requests).hasSize(1);
    }

    @Test
    void LLM_응답이_늦으면_504_시간초과() throws Exception {
        LLM.delayMs = 2500;
        translate(PC, "slow").andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("llm_timeout"));
    }

    @Test
    void LLM이_오류를_돌려주면_502() throws Exception {
        LLM.status = 500;
        translate(PC, "boom").andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("llm_bad_response"));
    }

    @Test
    void 대기열이_가득_차면_429_busy() throws Exception {
        LLM.delayMs = 500;
        int total = 6; // 실행 1 + 대기 3 + 넘침 2
        List<Thread> threads = new ArrayList<>();
        List<Integer> codes = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < total; i++) {
            Thread t = Thread.ofPlatform().start(() -> {
                try {
                    codes.add(translate(PC, "queue").andReturn().getResponse().getStatus());
                } catch (Exception e) {
                    codes.add(-1);
                }
            });
            threads.add(t);
        }
        for (Thread t : threads) t.join(15_000);
        assertThat(codes).hasSize(total);
        assertThat(codes.stream().filter(c -> c == 200).count()).isEqualTo(4);
        assertThat(codes.stream().filter(c -> c == 429).count()).isEqualTo(2);
    }

    @Test
    void 상태는_LLM_도달_여부와_연결된_안경_수를_준다() throws Exception {
        mvc.perform(get("/api/status").header("Authorization", PC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.llm.configured").value(true))
                .andExpect(jsonPath("$.llm.reachable").value(true))
                .andExpect(jsonPath("$.llm.model").value("fake-model"))
                .andExpect(jsonPath("$.glassesConnected").value(0));
    }

    @Test
    void 번역_결과와_오류가_WS로_푸시되고_원문은_로그에_남지_않는다(CapturedOutput output) throws Exception {
        WebSocketTest.Client c = new WebSocketTest.Client();
        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), c).join();
        ws.sendText("{\"type\":\"auth\",\"token\":\"test-glasses-token\"}", true);
        assertThat(c.messages.poll(3, TimeUnit.SECONDS)).contains("\"ready\"");

        String secret = "SECRETORIGINAL-xyz";
        LLM.content = "{\"sourceLang\":\"en\",\"translated\":\"SECRETTRANSLATED-abc\"}";
        translate(PC, secret).andExpect(status().isOk());
        String pushed = c.messages.poll(3, TimeUnit.SECONDS);
        assertThat(pushed).contains("\"type\":\"translation\"").contains("\"sourceLang\":\"en\"")
                .contains("SECRETTRANSLATED-abc").contains(secret).contains("\"ms\":").contains("\"model\":\"fake-model\"");

        mvc.perform(get("/api/status").header("Authorization", PC))
                .andExpect(jsonPath("$.glassesConnected").value(1));

        LLM.delayMs = 2500;
        LLM.content = "{\"sourceLang\":\"en\",\"translated\":\"SECRETLATE-1\"}";
        translate(PC, "SECRETSLOW-2").andExpect(status().isGatewayTimeout());
        String err = c.messages.poll(3, TimeUnit.SECONDS);
        assertThat(err).contains("\"type\":\"error\"").contains("llm_timeout").contains("번역 시간 초과");

        assertThat(output.getAll()).contains("translate ok").doesNotContain("SECRET")
                .doesNotContain("test-glasses-token").doesNotContain("test-pc-token");
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
    }
}
