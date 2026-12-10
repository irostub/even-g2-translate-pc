package me.nirobase.g2translate.message;

import java.time.Instant;

/**
 * 보관하는 글. 0단계 글(type=message)은 text 만, 번역 결과(type=translation)는 text(=번역문)와
 * sourceLang, original, translated, model, ms 를 함께 가진다.
 */
public record StoredMessage(String id, String type, String text, Instant at,
                            String sourceLang, String original, String model, Long ms) {
    public static final String MESSAGE = "message";
    public static final String TRANSLATION = "translation";

    public boolean isTranslation() {
        return TRANSLATION.equals(type);
    }
}
