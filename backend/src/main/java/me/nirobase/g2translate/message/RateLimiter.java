package me.nirobase.g2translate.message;

import org.springframework.stereotype.Component;

import java.time.Clock;

/** 분당 고정 창. PC 토큰은 하나뿐이라 전역 카운터 하나면 된다. */
@Component
public class RateLimiter {
    public static final int LIMIT_PER_MINUTE = 30;

    private final Clock clock;
    private long window = -1;
    private int count = 0;

    public RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** 허용되면 true, 한도를 넘으면 false. */
    public synchronized boolean tryAcquire() {
        long current = clock.millis() / 60_000;
        if (current != window) {
            window = current;
            count = 0;
        }
        if (count >= LIMIT_PER_MINUTE) {
            return false;
        }
        count++;
        return true;
    }
}
