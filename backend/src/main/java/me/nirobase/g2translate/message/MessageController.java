package me.nirobase.g2translate.message;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import me.nirobase.g2translate.config.G2tProperties;
import me.nirobase.g2translate.config.TokenAuth;
import me.nirobase.g2translate.ws.GlassesSocketHandler;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api")
public class MessageController {
    static final int MAX_TEXT = 5000;

    public record MessageRequest(String text) {
    }

    /**
     * type=message 는 id, text, at 만. type=translation 은 text(=번역문, 0단계 클라이언트 호환)에
     * sourceLang, original, translated, model, ms 가 더 붙는다.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessageResponse(String id, String type, String text, Instant at,
                                  String sourceLang, String original, String translated,
                                  String model, Long ms) {
        static MessageResponse of(StoredMessage m) {
            return new MessageResponse(m.id(), m.type(), m.text(), m.at(), m.sourceLang(), m.original(),
                    m.isTranslation() ? m.text() : null, m.model(), m.ms());
        }
    }

    public record PostResult(String id, Instant at, int delivered) {
    }

    private final G2tProperties props;
    private final MessageStore store;
    private final RateLimiter rateLimiter;
    private final GlassesSocketHandler sockets;

    public MessageController(G2tProperties props, MessageStore store, RateLimiter rateLimiter,
                             GlassesSocketHandler sockets) {
        this.props = props;
        this.store = store;
        this.rateLimiter = rateLimiter;
        this.sockets = sockets;
    }

    @Operation(summary = "PC가 보낸 글을 저장하고 안경 연결에 푸시한다 (PC 토큰)")
    @PostMapping("/messages")
    public ResponseEntity<PostResult> post(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody MessageRequest request) {
        if (!TokenAuth.matches(props.pcToken(), TokenAuth.bearer(authorization))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized");
        }
        if (!rateLimiter.tryAcquire()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate limit exceeded");
        }
        String text = request.text();
        if (text == null || text.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "text is required");
        }
        if (text.length() > MAX_TEXT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "text must be at most " + MAX_TEXT + " characters");
        }
        StoredMessage m = store.add(text);
        int delivered = sockets.broadcast(m);
        return ResponseEntity.status(HttpStatus.CREATED).body(new PostResult(m.id(), m.at(), delivered));
    }

    @Operation(summary = "최근 글을 최신순으로 돌려준다 (안경 토큰)")
    @GetMapping("/latest")
    public List<MessageResponse> latest(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(defaultValue = "20") int limit) {
        if (!TokenAuth.matches(props.glassesToken(), TokenAuth.bearer(authorization))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized");
        }
        if (limit < 1 || limit > MessageStore.MAX_MESSAGES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "limit must be between 1 and 20");
        }
        return store.latest(limit).stream()
                .map(MessageResponse::of)
                .toList();
    }
}
