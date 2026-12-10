package me.nirobase.g2translate.translate;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import me.nirobase.g2translate.config.G2tProperties;
import me.nirobase.g2translate.config.TokenAuth;
import me.nirobase.g2translate.message.ApiException;
import me.nirobase.g2translate.message.MessageStore;
import me.nirobase.g2translate.message.RateLimiter;
import me.nirobase.g2translate.message.StoredMessage;
import me.nirobase.g2translate.ws.GlassesSocketHandler;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api")
public class TranslateController {
    static final int MAX_TEXT = 5000;

    public record TranslateRequest(String text) {
    }

    public record TranslateResponse(String id, String sourceLang, String original, String translated,
                                    String model, long ms, Instant at) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LlmState(boolean configured, boolean reachable, String model, String error) {
    }

    public record StatusResponse(LlmState llm, int glassesConnected) {
    }

    private final G2tProperties props;
    private final RateLimiter rateLimiter;
    private final TranslationService translation;
    private final StatusService status;
    private final GlassesSocketHandler sockets;

    public TranslateController(G2tProperties props, RateLimiter rateLimiter, TranslationService translation,
                               StatusService status, GlassesSocketHandler sockets) {
        this.props = props;
        this.rateLimiter = rateLimiter;
        this.translation = translation;
        this.status = status;
        this.sockets = sockets;
    }

    private void requirePc(String authorization) {
        if (!TokenAuth.matches(props.pcToken(), TokenAuth.bearer(authorization))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized");
        }
    }

    @Operation(summary = "글을 한국어로 번역해 저장하고 안경에 푸시한다 (PC 토큰). "
            + "오류 code: llm_unavailable(503), llm_timeout(504), llm_bad_response(502), busy(429)")
    @PostMapping("/translate")
    public TranslateResponse translate(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody TranslateRequest request) {
        requirePc(authorization);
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
        StoredMessage m = translation.translate(text);
        return new TranslateResponse(m.id(), m.sourceLang(), m.original(), m.text(), m.model(), m.ms(), m.at());
    }

    @Operation(summary = "번역 서버(LM Studio) 연결 상태와 연결된 안경 수 (PC 토큰)")
    @GetMapping("/status")
    public StatusResponse status(@RequestHeader(value = "Authorization", required = false) String authorization) {
        requirePc(authorization);
        StatusService.LlmStatus s = status.llm();
        return new StatusResponse(new LlmState(s.configured(), s.reachable(), s.model(), s.error()),
                sockets.connectedCount());
    }
}
