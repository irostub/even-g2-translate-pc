package me.nirobase.g2translate.translate;

import me.nirobase.g2translate.config.LlmProperties;
import org.springframework.stereotype.Service;

import java.time.Clock;

/** LM Studio 도달 여부. 결과를 짧게(기본 10초) 캐시한다. */
@Service
public class StatusService {
    public record LlmStatus(boolean configured, boolean reachable, String model, String error) {
    }

    private final LlmProperties props;
    private final LlmClient llm;
    private final Clock clock;
    private LlmStatus cached;
    private long cachedAt;

    public StatusService(LlmProperties props, LlmClient llm, Clock clock) {
        this.props = props;
        this.llm = llm;
        this.clock = clock;
    }

    public synchronized LlmStatus llm() {
        long now = clock.millis();
        if (cached != null && now - cachedAt < props.statusCacheTtl().toMillis() && now >= cachedAt) {
            return cached;
        }
        String model = props.model().isBlank() ? null : props.model();
        LlmStatus s;
        if (!props.configured()) {
            s = new LlmStatus(false, false, model, "LLM_BASE_URL 설정 안 됨");
        } else if (llm.reachable()) {
            s = new LlmStatus(true, true, model, null);
        } else {
            s = new LlmStatus(true, false, model, "번역 서버 꺼짐");
        }
        cached = s;
        cachedAt = now;
        return s;
    }
}
