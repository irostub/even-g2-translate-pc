package me.nirobase.g2translate.message;

import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

/** 메모리에 최근 20개만 두고, 30분이 지난 것은 조회에서 뺀다. */
@Component
public class MessageStore {
    public static final int MAX_MESSAGES = 20;
    public static final Duration TTL = Duration.ofMinutes(30);

    private final Clock clock;
    private final Deque<StoredMessage> messages = new ArrayDeque<>(); // 앞쪽이 최신

    public MessageStore(Clock clock, ThreadPoolTaskScheduler g2tScheduler) {
        this.clock = clock;
        g2tScheduler.scheduleWithFixedDelay(this::purgeExpired, Duration.ofMinutes(1));
    }

    /** 만료된 글을 메모리에서 지운다. add, latest, 1분 주기 정리가 부른다. */
    public synchronized void purgeExpired() {
        Instant oldestAllowed = Instant.now(clock).minus(TTL);
        messages.removeIf(m -> !m.at().isAfter(oldestAllowed));
    }

    public synchronized int size() {
        return messages.size();
    }

    public synchronized StoredMessage add(String text) {
        purgeExpired();
        return push(new StoredMessage(UUID.randomUUID().toString(), StoredMessage.MESSAGE, text,
                Instant.now(clock).truncatedTo(ChronoUnit.MILLIS), null, null, null, null));
    }

    public synchronized StoredMessage addTranslation(String original, String sourceLang, String translated,
                                                     String model, long ms) {
        purgeExpired();
        return push(new StoredMessage(UUID.randomUUID().toString(), StoredMessage.TRANSLATION, translated,
                Instant.now(clock).truncatedTo(ChronoUnit.MILLIS), sourceLang, original, model, ms));
    }

    private StoredMessage push(StoredMessage m) {
        messages.addFirst(m);
        while (messages.size() > MAX_MESSAGES) {
            messages.removeLast();
        }
        return m;
    }

    /** 최근 것부터, 만료되지 않은 것만 최대 limit개. */
    public synchronized List<StoredMessage> latest(int limit) {
        purgeExpired();
        List<StoredMessage> out = new ArrayList<>();
        for (StoredMessage m : messages) {
            if (out.size() >= limit) break;
            out.add(m);
        }
        return out;
    }

    /** 테스트용 초기화. */
    public synchronized void clear() {
        messages.clear();
    }
}
