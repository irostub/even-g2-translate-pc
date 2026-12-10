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

        if (KoreanCheck.isAlmostKorean(text)) {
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
        TranslationParser.Parsed p = request(text, null, length, started);
        int retry = 0;
        boolean replied = repliedInsteadOfTranslating(text, p);
        if (replied || KoreanCheck.needsRetry(resultText(text, p))) {
            retry = 1;
            TranslationParser.Parsed second = requestOrNull(text, p.translated(), length, started);
            if (second != null && (replied
                    ? !repliedInsteadOfTranslating(text, second) && KoreanCheck.count(second.translated()).letters() > 0
                    : better(resultText(text, second), resultText(text, p)))) {
                p = second;
            }
        }
        String translated = resultText(text, p);
        long ms = (System.nanoTime() - started) / 1_000_000;
        StoredMessage m = store.addTranslation(text, p.sourceLang(), translated, modelName(), ms);
        sockets.broadcast(m);
        log.info("translate ok len={} lang={} model={} ms={} retry={} result=ok", length, p.sourceLang(), modelName(), ms, retry);
        return m;
    }

    /** 한국어가 아닌 원문을 모델이 ko 라고 하면 번역 대신 답장을 쓴 것으로 본다. */
    private static boolean repliedInsteadOfTranslating(String text, TranslationParser.Parsed p) {
        return p.sourceLang().equals("ko") && !KoreanCheck.isAlmostKorean(text);
    }

    /** 모델이 ko 라고 답해도 원문이 순수 한국어가 아니면(섞인 글) 번역문을 쓴다. */
    private static String resultText(String text, TranslationParser.Parsed p) {
        return p.sourceLang().equals("ko") && KoreanCheck.isAlmostKorean(text) ? text : p.translated();
    }

    private static boolean better(String candidate, String current) {
        KoreanCheck.Counts c = KoreanCheck.count(candidate);
        if (c.letters() == 0) return false; // 숫자·기호뿐인 재시도 결과로 첫 결과를 밀어내지 않는다
        boolean candidateBroken = KoreanCheck.hasBrokenWord(candidate);
        if (candidateBroken != KoreanCheck.hasBrokenWord(current)) return !candidateBroken; // 깨진 단어 없는 쪽 우선
        return c.nonKoreanRatio() < KoreanCheck.count(current).nonKoreanRatio();
    }

    /** 재시도는 실패해도 첫 결과가 있으므로 오류로 만들지 않는다(실패 푸시도 하지 않는다). */
    private TranslationParser.Parsed requestOrNull(String text, String previous, int length, long started) {
        try {
            return request(text, previous, length, started, false);
        } catch (ApiException e) {
            return null;
        }
    }

    private TranslationParser.Parsed request(String text, String previous, int length, long started) {
        return request(text, previous, length, started, true);
    }

    private TranslationParser.Parsed request(String text, String previous, int length, long started, boolean reportFailure) {
        String content;
        try {
            content = llm.chat(text, previous);
        } catch (LlmClient.LlmException e) {
            if (!reportFailure) throw new ApiException(HttpStatus.BAD_GATEWAY, "retry failed", "llm_bad_response");
            switch (e.failure()) {
                case TIMEOUT -> throw fail(HttpStatus.GATEWAY_TIMEOUT, "llm_timeout", "번역 시간 초과", length, started);
                case BAD_RESPONSE -> throw fail(HttpStatus.BAD_GATEWAY, "llm_bad_response", "번역 서버 응답 오류", length, started);
                default -> throw fail(HttpStatus.SERVICE_UNAVAILABLE, "llm_unavailable", "번역 서버 꺼짐", length, started);
            }
        }
        return TranslationParser.parse(json, content).orElseThrow(() -> reportFailure
                ? fail(HttpStatus.BAD_GATEWAY, "llm_bad_response", "번역 서버 응답 오류", length, started)
                : new ApiException(HttpStatus.BAD_GATEWAY, "retry failed", "llm_bad_response"));
    }

    private String modelName() {
        String name = llm.modelName();
        return name == null ? "default" : name;
    }

    /** 로그를 남기고 안경에 오류를 푸시한 뒤, 던질 예외를 돌려준다. */
    private ApiException fail(HttpStatus status, String code, String message, int length, long started) {
        long ms = (System.nanoTime() - started) / 1_000_000;
        log.warn("translate failed len={} model={} ms={} result={}", length, modelName(), ms, code);
        sockets.broadcastError(code, message, Instant.now(clock).truncatedTo(ChronoUnit.MILLIS));
        return new ApiException(status, message, code);
    }
}
