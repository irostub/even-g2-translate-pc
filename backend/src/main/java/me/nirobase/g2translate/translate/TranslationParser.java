package me.nirobase.g2translate.translate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** 모델 응답 content 에서 {sourceLang, translated} 를 꺼낸다. 실패하면 비어 있는 Optional. */
final class TranslationParser {
    record Parsed(String sourceLang, String translated) {
    }

    private static final Pattern THINK = Pattern.compile("<think>.*?</think>", Pattern.DOTALL);
    private static final Pattern LANG = Pattern.compile("^[A-Za-z]{2,3}(-[A-Za-z]{2,4})?$");

    private TranslationParser() {
    }

    static Optional<Parsed> parse(JsonMapper json, String content) {
        if (content == null) return Optional.empty();
        String s = THINK.matcher(content).replaceAll("").strip();
        if (s.startsWith("```")) {
            s = s.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").strip();
        }
        if (s.isEmpty()) return Optional.empty();

        Optional<Parsed> fromJson = fromJson(json, s);
        if (fromJson.isPresent()) return fromJson;

        // 대체 규칙: 첫 줄이 언어 코드, 나머지가 번역문
        int nl = s.indexOf('\n');
        if (nl > 0) {
            String first = s.substring(0, nl).strip();
            String rest = s.substring(nl + 1).strip();
            if (LANG.matcher(first).matches() && !rest.isEmpty()) {
                return Optional.of(new Parsed(normalizeLang(first), rest));
            }
        }
        return Optional.empty();
    }

    private static Optional<Parsed> fromJson(JsonMapper json, String s) {
        Optional<Parsed> p = tryJson(json, s);
        if (p.isPresent()) return p;
        int a = s.indexOf('{');
        int b = s.lastIndexOf('}');
        if (a >= 0 && b > a) return tryJson(json, s.substring(a, b + 1));
        return Optional.empty();
    }

    private static Optional<Parsed> tryJson(JsonMapper json, String s) {
        try {
            JsonNode n = json.readTree(s);
            JsonNode lang = n.path("sourceLang");
            JsonNode tr = n.path("translated");
            if (lang.isString() && tr.isString() && !tr.asString().isBlank()) {
                return Optional.of(new Parsed(normalizeLang(lang.asString()), tr.asString().strip()));
            }
        } catch (RuntimeException e) {
            // 본문이 섞일 수 있어 메시지는 쓰지 않는다
        }
        return Optional.empty();
    }

    static String normalizeLang(String raw) {
        String s = raw.strip().toLowerCase(Locale.ROOT);
        if (s.equals("mixed")) return s;
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        return LANG.matcher(s).matches() ? s : "und";
    }
}
