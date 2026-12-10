package me.nirobase.g2translate.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * 환경변수 G2T_PC_TOKEN, G2T_GLASSES_TOKEN, G2T_ALLOWED_ORIGINS 로 채워진다.
 * 토큰이 비어 있으면 해당 인증은 항상 거부한다.
 */
@ConfigurationProperties("g2t")
public record G2tProperties(
        @DefaultValue("") String pcToken,
        @DefaultValue("") String glassesToken,
        @DefaultValue("*") String allowedOrigins,
        @DefaultValue("5s") Duration wsAuthTimeout,
        @DefaultValue("30s") Duration wsPingInterval) {

    public String[] allowedOriginList() {
        String[] parts = allowedOrigins.split(",");
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String p : parts) {
            if (!p.isBlank()) out.add(p.trim());
        }
        return out.isEmpty() ? new String[]{"*"} : out.toArray(new String[0]);
    }
}
