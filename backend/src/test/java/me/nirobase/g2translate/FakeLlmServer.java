package me.nirobase.g2translate;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/** 테스트용 OpenAI 호환 가짜 서버. 포트는 랜덤. chat 응답 content 와 지연을 바꿀 수 있다. */
public class FakeLlmServer {
    private final HttpServer server;
    public volatile String content = "{\"sourceLang\":\"en\",\"translated\":\"안녕하세요\"}";
    public volatile long delayMs = 0;
    public volatile int status = 200;
    /** 비어 있지 않으면 요청마다 하나씩 꺼내 content 대신 응답한다. */
    public final ConcurrentLinkedQueue<String> queue = new ConcurrentLinkedQueue<>();
    public final List<String> requests = new CopyOnWriteArrayList<>();
    public final AtomicReference<String> lastRequest = new AtomicReference<>();
    public final AtomicReference<String> lastAuthorization = new AtomicReference<>();

    public FakeLlmServer() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/models", ex -> reply(ex, 200, "{\"data\":[{\"id\":\"fake\"}]}"));
        server.createContext("/v1/chat/completions", ex -> {
            lastAuthorization.set(ex.getRequestHeaders().getFirst("Authorization"));
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastRequest.set(reqBody);
            requests.add(reqBody);
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            String next = queue.poll();
            String escaped = (next != null ? next : content).replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
            reply(ex, status, "{\"model\":\"fake-served-model\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"" + escaped + "\"}}]}");
        });
        server.start();
    }

    private static void reply(HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        try {
            ex.sendResponseHeaders(code, bytes.length);
            ex.getResponseBody().write(bytes);
        } catch (IOException ignored) {
            // 클라이언트가 먼저 끊은 경우(시간 초과 테스트)
        } finally {
            ex.close();
        }
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        content = "{\"sourceLang\":\"en\",\"translated\":\"안녕하세요\"}";
        delayMs = 0;
        status = 200;
        queue.clear();
        requests.clear();
        lastRequest.set(null);
        lastAuthorization.set(null);
    }

    public void stop() {
        server.stop(0);
    }
}
