package me.nirobase.g2translate.pair;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;

/**
 * 6자리 연결 코드. 메모리에만 두고, 5분 유효, 한 번만 쓸 수 있고, 새로 만들면 이전 코드는 무효다.
 * 틀린 시도가 5번이면 그 코드는 무효다. 코드 값은 로그에 남기지 않는다.
 */
@Service
public class PairingService {
    public static final Duration TTL = Duration.ofMinutes(5);
    public static final int MAX_WRONG = 5;
    public static final int IP_LIMIT_PER_MINUTE = 10;

    public record Issued(String code, Instant expiresAt) {
    }

    public enum Result { OK, INVALID, RATE_LIMITED }

    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    private byte[] code;
    private Instant expiresAt;
    private int wrong;

    private final Map<String, long[]> ipWindows = new HashMap<>(); // ip -> {분 창, 횟수}

    public PairingService(Clock clock) {
        this.clock = clock;
    }

    public synchronized Issued start() {
        String c = String.format("%06d", random.nextInt(1_000_000));
        code = c.getBytes(StandardCharsets.UTF_8);
        expiresAt = Instant.now(clock).plus(TTL).truncatedTo(ChronoUnit.MILLIS);
        wrong = 0;
        return new Issued(c, expiresAt);
    }

    public synchronized Result claim(String ip, String provided) {
        if (!allowIp(ip)) return Result.RATE_LIMITED;
        if (code == null || !Instant.now(clock).isBefore(expiresAt)) {
            code = null;
            return Result.INVALID;
        }
        byte[] given = provided == null ? new byte[0] : provided.strip().getBytes(StandardCharsets.UTF_8);
        if (MessageDigest.isEqual(code, given)) {
            code = null; // 한 번만
            return Result.OK;
        }
        if (++wrong >= MAX_WRONG) code = null;
        return Result.INVALID;
    }

    private boolean allowIp(String ip) {
        long window = clock.millis() / 60_000;
        if (ipWindows.size() > 1000) {
            ipWindows.values().removeIf(w -> w[0] != window);
            if (ipWindows.size() > 1000 && !ipWindows.containsKey(ip)) return false;
        }
        long[] w = ipWindows.computeIfAbsent(ip, k -> new long[]{window, 0});
        if (w[0] != window) {
            w[0] = window;
            w[1] = 0;
        }
        return ++w[1] <= IP_LIMIT_PER_MINUTE;
    }
}
