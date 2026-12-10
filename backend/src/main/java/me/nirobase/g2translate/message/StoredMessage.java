package me.nirobase.g2translate.message;

import java.time.Instant;

public record StoredMessage(String id, String text, Instant at) {
}
