package me.nirobase.g2translate.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** 환경변수 LLM_BASE_URL, LLM_MODEL 로 채워진다. baseUrl 이 비어 있으면 번역은 503. */
@ConfigurationProperties("g2t.llm")
public record LlmProperties(
        @DefaultValue("") String baseUrl,
        @DefaultValue("") String model,
        @DefaultValue("30s") Duration timeout,
        @DefaultValue("3s") Duration statusTimeout,
        @DefaultValue("10s") Duration statusCacheTtl,
        @DefaultValue("3") int maxQueue) {

    public boolean configured() {
        return !baseUrl.isBlank();
    }

    /** 끝의 슬래시를 뗀 주소. */
    public String normalizedBaseUrl() {
        return baseUrl.trim().replaceAll("/+$", "");
    }
}
