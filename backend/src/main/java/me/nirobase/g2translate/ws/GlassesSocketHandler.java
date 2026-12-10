package me.nirobase.g2translate.ws;

import me.nirobase.g2translate.config.G2tProperties;
import me.nirobase.g2translate.config.TokenAuth;
import me.nirobase.g2translate.message.StoredMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 안경(플러그인) WebSocket. 첫 메시지 {"type":"auth","token":"..."} 로 인증한 연결에만 푸시한다.
 * 글 내용(text)은 로그에 남기지 않는다. ack 는 id 와 지연(ms)만 INFO 로 남긴다.
 */
@Component
public class GlassesSocketHandler extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(GlassesSocketHandler.class);
    private static final int MAX_TRACKED_IDS = 50;
    private static final int SEND_TIME_LIMIT_MS = 5000;
    private static final int SEND_BUFFER_LIMIT = 512 * 1024;

    private static final class Conn {
        final WebSocketSession session; // 송신 시간·버퍼 제한이 걸린 래퍼
        volatile boolean authed;
        volatile long lastFrameAt;
        final Map<String, Long> sentAt = new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                return size() > MAX_TRACKED_IDS;
            }
        };

        Conn(WebSocketSession session, long now) {
            this.session = new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT);
            this.lastFrameAt = now;
        }
    }

    private final G2tProperties props;
    private final JsonMapper json;
    private final Clock clock;
    private final TaskScheduler scheduler;
    private final Map<String, Conn> conns = new ConcurrentHashMap<>();

    public GlassesSocketHandler(G2tProperties props, JsonMapper json, Clock clock,
                                org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler g2tScheduler) {
        this.props = props;
        this.json = json;
        this.clock = clock;
        this.scheduler = g2tScheduler;
        scheduler.scheduleWithFixedDelay(this::pingAll, props.wsPingInterval());
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Conn conn = new Conn(session, clock.millis());
        conns.put(session.getId(), conn);
        log.info("ws connected sessions={}", conns.size());
        scheduler.schedule(() -> {
            if (!conn.authed) {
                log.info("ws auth timeout");
                close(session, "auth timeout");
            }
        }, Instant.now().plus(props.wsAuthTimeout()));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        conns.remove(session.getId());
        log.info("ws closed code={} sessions={}", status.getCode(), conns.size());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Conn conn = conns.get(session.getId());
        if (conn == null) return;
        conn.lastFrameAt = clock.millis();
        JsonNode node;
        try {
            node = json.readTree(message.getPayload());
        } catch (RuntimeException e) {
            if (!conn.authed) close(session, "bad message");
            return;
        }
        String type = node.path("type").asString("");
        if (!conn.authed) {
            if (type.equals("auth") && TokenAuth.matches(props.glassesToken(), node.path("token").asString(null))) {
                conn.authed = true;
                send(conn, "{\"type\":\"ready\"}");
            } else {
                log.info("ws auth rejected");
                close(session, "unauthorized");
            }
            return;
        }
        if (type.equals("ack")) {
            String id = node.path("id").asString("");
            Long sent;
            synchronized (conn.sentAt) {
                sent = conn.sentAt.get(id);
            }
            if (sent != null) {
                log.info("ack id={} latencyMs={}", id, clock.millis() - sent);
            } else {
                // 클라이언트가 보낸 문자열은 로그에 쓰지 않는다
                log.info("ack latencyMs=unknown");
            }
        }
        // pong 등 나머지는 무시
    }

    /** 인증된 모든 연결에 보내고, 실제로 보낸 연결 수를 돌려준다. */
    public int broadcast(StoredMessage m) {
        String payload = json.writeValueAsString(Map.of(
                "type", "message", "id", m.id(), "text", m.text(), "at", m.at().toString()));
        int delivered = 0;
        for (Conn conn : conns.values()) {
            if (!conn.authed) continue;
            synchronized (conn.sentAt) {
                conn.sentAt.put(m.id(), clock.millis());
            }
            if (send(conn, payload)) delivered++;
        }
        return delivered;
    }

    private void pingAll() {
        long now = clock.millis();
        long maxSilence = props.wsPingInterval().toMillis() * 2;
        for (Conn conn : conns.values()) {
            if (!conn.authed) continue;
            if (now - conn.lastFrameAt > maxSilence) {
                log.info("ws silent too long, closing");
                close(conn.session, "no pong");
            } else {
                send(conn, "{\"type\":\"ping\"}");
            }
        }
    }

    private boolean send(Conn conn, String payload) {
        WebSocketSession s = conn.session;
        try {
            if (!s.isOpen()) return false;
            s.sendMessage(new TextMessage(payload));
            return true;
        } catch (IOException | RuntimeException e) {
            log.warn("ws send failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    private void close(WebSocketSession session, String reason) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION.withReason(reason));
        } catch (IOException | RuntimeException e) {
            log.debug("ws close failed: {}", e.getClass().getSimpleName());
        }
    }
}
