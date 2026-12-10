package me.nirobase.g2translate.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 상수 시간 토큰 비교. 기대 토큰이 비어 있으면 항상 거부한다. */
public final class TokenAuth {
    private TokenAuth() {
    }

    public static boolean matches(String expected, String provided) {
        if (expected == null || expected.isEmpty() || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    /** "Bearer xxx" 헤더에서 토큰만 꺼낸다. 형식이 다르면 null. */
    public static String bearer(String header) {
        if (header == null || header.length() < 7 || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return header.substring(7).trim();
    }
}
