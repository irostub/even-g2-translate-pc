package me.nirobase.g2translate.translate;

import me.nirobase.g2translate.config.LlmProperties;
import me.nirobase.g2translate.message.ApiException;
import me.nirobase.g2translate.message.MessageStore;
import me.nirobase.g2translate.message.StoredMessage;
import me.nirobase.g2translate.ws.GlassesSocketHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 번역은 한 번에 하나(GPU 하나), 대기는 최대 maxQueue 개. 로그에는 길이·언어·모델·ms·결과 코드만 남긴다.
 */
@Service
public class TranslationService {
    private static final Logger log = LoggerFactory.getLogger(TranslationService.class);

    private final LlmProperties props;
    private final LlmClient llm;
    private final MessageStore store;
    private final GlassesSocketHandler sockets;
    private final JsonMapper json;
    private final Clock clock;
    private final Semaphore running = new Semaphore(1, true);
    private final AtomicInteger inFlight = new AtomicInteger();

    public TranslationService(LlmProperties props, LlmClient llm, MessageStore store,
                              GlassesSocketHandler sockets, JsonMapper json, Clock clock) {
        this.props = props;
        this.llm = llm;
        this.store = store;
        this.sockets = sockets;
        this.json = json;
        this.clock = clock;
    }

    public StoredMessage translate(String text) {
        long started = System.nanoTime();
        int length = text.length();

        if (isKorean(text)) {
            StoredMessage m = store.addTranslation(text, "ko", text, "none", 0);
            sockets.broadcast(m);
            log.info("translate ok len={} lang=ko model=none ms=0 result=skipped_korean", length);
            return m;
        }
        if (!props.configured()) {
            throw fail(HttpStatus.SERVICE_UNAVAILABLE, "llm_unavailable", "번역 서버 꺼짐", length, started);
        }
        if (inFlight.incrementAndGet() > 1 + props.maxQueue()) {
            inFlight.decrementAndGet();
            log.info("translate rejected len={} result=busy", length);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "번역 대기열이 가득 찼습니다", "busy");
        }
        try {
            try {
                running.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw fail(HttpStatus.SERVICE_UNAVAILABLE, "llm_unavailable", "번역 서버 꺼짐", length, started);
            }
            try {
                return callLlm(text, length, started);
            } finally {
                running.release();
            }
        } finally {
            inFlight.decrementAndGet();
        }
    }

    private StoredMessage callLlm(String text, int length, long started) {
        String content;
        try {
            content = llm.chat(text);
        } catch (LlmClient.LlmException e) {
            switch (e.failure()) {
                case TIMEOUT -> throw fail(HttpStatus.GATEWAY_TIMEOUT, "llm_timeout", "번역 시간 초과", length, started);
                case BAD_RESPONSE -> throw fail(HttpStatus.BAD_GATEWAY, "llm_bad_response", "번역 서버 응답 오류", length, started);
                default -> throw fail(HttpStatus.SERVICE_UNAVAILABLE, "llm_unavailable", "번역 서버 꺼짐", length, started);
            }
        }
        TranslationParser.Parsed p = TranslationParser.parse(json, content).orElseThrow(
                () -> fail(HttpStatus.BAD_GATEWAY, "llm_bad_response", "번역 서버 응답 오류", length, started));
        String translated = p.sourceLang().equals("ko") ? text : p.translated();
        long ms = (System.nanoTime() - started) / 1_000_000;
        StoredMessage m = store.addTranslation(text, p.sourceLang(), translated, modelName(), ms);
        sockets.broadcast(m);
        log.info("translate ok len={} lang={} model={} ms={} result=ok", length, p.sourceLang(), modelName(), ms);
        return m;
    }

    private String modelName() {
        return props.model().isBlank() ? "default" : props.model();
    }

    /** 로그를 남기고 안경에 오류를 푸시한 뒤, 던질 예외를 돌려준다. */
    private ApiException fail(HttpStatus status, String code, String message, int length, long started) {
        long ms = (System.nanoTime() - started) / 1_000_000;
        log.warn("translate failed len={} model={} ms={} result={}", length, modelName(), ms, code);
        sockets.broadcastError(code, message, Instant.now(clock).truncatedTo(ChronoUnit.MILLIS));
        return new ApiException(status, message, code);
    }

    /** 한글 음절이 글자(letter) 중 절반 이상이면 한국어로 본다. 글자가 없으면 false. */
    static boolean isKorean(String text) {
        int letters = 0;
        int hangul = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) continue;
            letters++;
            if ((cp >= 0xAC00 && cp <= 0xD7A3) || (cp >= 0x3131 && cp <= 0x318E)) hangul++;
        }
        return letters > 0 && hangul * 2 >= letters;
    }
}
