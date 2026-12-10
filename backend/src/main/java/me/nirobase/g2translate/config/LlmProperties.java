package me.nirobase.g2translate.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** 환경변수 LLM_BASE_URL, LLM_MODEL, LLM_API_KEY 로 채워진다. baseUrl 이 비어 있으면 번역은 503. apiKey 가 있으면 Bearer 로 보낸다. */
@ConfigurationProperties("g2t.llm")
public record LlmProperties(
        @DefaultValue("") String baseUrl,
        @DefaultValue("") String model,
        @DefaultValue("") String apiKey,
        @DefaultValue("30s") Duration timeout,
        @DefaultValue("3s") Duration statusTimeout,
        @DefaultValue("10s") Duration statusCacheTtl,
        @DefaultValue("3") int maxQueue) {

    /** apiKey 가 로그에 찍히지 않게 가린다. */
    @Override
    public String toString() {
        return "LlmProperties[baseUrl=" + baseUrl + ", model=" + model
                + ", apiKey=" + (apiKey.isBlank() ? "" : "***") + ", timeout=" + timeout + "]";
    }

    public boolean configured() {
        return !baseUrl.isBlank();
    }

    /** 끝의 슬래시를 뗀 주소. */
    public String normalizedBaseUrl() {
        return baseUrl.trim().replaceAll("/+$", "");
    }
}
