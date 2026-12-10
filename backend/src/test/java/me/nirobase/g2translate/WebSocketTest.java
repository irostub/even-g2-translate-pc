package me.nirobase.g2translate;

import me.nirobase.g2translate.message.MessageStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "g2t.ws-auth-timeout=1s")
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
@Import(TestClockConfig.class)
class WebSocketTest {
    private static final AtomicLong WINDOW = new AtomicLong();

    @LocalServerPort int port;
    @Autowired MutableClock clock;
    @Autowired MessageStore store;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        store.clear();
        clock.set(Instant.parse("2027-01-01T00:00:00Z").plus(Duration.ofHours(WINDOW.incrementAndGet())));
    }

    /** 받은 텍스트 프레임과 닫힘 코드를 모아 두는 리스너 */
    static class Client implements WebSocket.Listener {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                messages.add(buf.toString());
                buf.setLength(0);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            closed.complete(-1);
        }
    }

    private WebSocket connect(Client c) {
        return http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), c).join();
    }

    private int post(String text) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/messages"))
                .header("Authorization", "Bearer test-pc-token")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"" + text + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(201);
        return Integer.parseInt(r.body().replaceAll(".*\"delivered\":(\\d+).*", "$1"));
    }

    @Test
    void 인증하면_ready_이후_푸시를_받고_ack는_로그에_id와_지연만_남는다(CapturedOutput output) throws Exception {
        Client c = new Client();
        WebSocket ws = connect(c);
        ws.sendText("{\"type\":\"auth\",\"token\":\"test-glasses-token\"}", true);
        assertThat(c.messages.poll(3, TimeUnit.SECONDS)).contains("\"ready\"");

        String secret = "SECRET-원문-번역문-12345";
        assertThat(post(secret)).isEqualTo(1);
        String pushed = c.messages.poll(3, TimeUnit.SECONDS);
        assertThat(pushed).contains("\"type\":\"message\"").contains(secret);

        String id = pushed.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        clock.advance(Duration.ofMillis(250));
        ws.sendText("{\"type\":\"ack\",\"id\":\"" + id + "\"}", true);
        ws.sendText("{\"type\":\"pong\"}", true);

        long deadline = System.currentTimeMillis() + 3000;
        while (!output.getAll().contains("ack id=" + id) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(output.getAll()).contains("ack id=" + id + " latencyMs=250");
        // 원문·번역문과 토큰은 로그에 남지 않는다
        assertThat(output.getAll()).doesNotContain("SECRET-").doesNotContain("test-glasses-token")
                .doesNotContain("test-pc-token");
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
    }

    @Test
    void 토큰이_틀리면_정책위반_1008로_닫히고_푸시를_받지_못한다() throws Exception {
        Client c = new Client();
        WebSocket ws = connect(c);
        ws.sendText("{\"type\":\"auth\",\"token\":\"nope\"}", true);
        assertThat(c.closed.get(3, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(post("hello")).isZero();
        assertThat(c.messages).isEmpty();
    }

    @Test
    void 인증_메시지가_없으면_타임아웃으로_닫히고_인증_전_연결은_푸시를_받지_못한다() throws Exception {
        Client authed = new Client();
        WebSocket ws = connect(authed);
        ws.sendText("{\"type\":\"auth\",\"token\":\"test-glasses-token\"}", true);
        assertThat(authed.messages.poll(3, TimeUnit.SECONDS)).contains("\"ready\"");

        Client anonymous = new Client();
        connect(anonymous);
        assertThat(post("before-auth")).isEqualTo(1); // 인증된 연결 하나에만 전달
        assertThat(authed.messages.poll(3, TimeUnit.SECONDS)).contains("before-auth");
        assertThat(anonymous.closed.get(4, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(anonymous.messages).isEmpty();
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
    }
}
