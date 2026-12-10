package me.nirobase.g2translate.translate;

import java.util.regex.Pattern;

/**
 * 한국어 판정과 번역 결과 검사. URL·이메일·백틱 코드는 그대로 두는 것이 맞으므로 세기 전에 뺀다.
 * <ul>
 *   <li>번역 결과가 "한국어 아님": 가나 1자 이상, 한자 {@value #MAX_HAN}자 초과, 라틴 글자 비율 30% 초과.
 *       한자 1~2자는 한국어 문장 속 한자어 병기 정도로 보고 허용한다.
 *       한글 음절 바로 뒤에 라틴 글자가 붙은 깨진 단어도 재시도한다.
 *       반대 순서(라틴 뒤 조사)는 정상 표기일 수 있어 허용한다.</li>
 *   <li>원문을 LLM 없이 통과: 가나·한자 0자, 라틴 비율 20% 이하, 한글 비율 50% 이상.</li>
 * </ul>
 */
final class KoreanCheck {
    static final int MAX_HAN = 2;
    static final double MAX_LATIN_RATIO_RESULT = 0.30;
    static final double MAX_LATIN_RATIO_SKIP = 0.20;

    private static final Pattern IGNORED = Pattern.compile(
            "`[^`]*`|https?://\\S+|www\\.\\S+|[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");

    private static final Pattern HANGUL_THEN_LATIN = Pattern.compile("[\\uAC00-\\uD7A3][A-Za-z]");

    private KoreanCheck() {
    }

    record Counts(int letters, int hangul, int kana, int han, int latin) {
        /** 한글이 아닌 (가나+한자+라틴) 글자 비율. 두 결과 중 나은 쪽을 고를 때 쓴다. */
        double nonKoreanRatio() {
            return letters == 0 ? 0 : (double) (kana + han + latin) / letters;
        }
    }

    static Counts count(String text) {
        String s = IGNORED.matcher(text).replaceAll(" ");
        int letters = 0, hangul = 0, kana = 0, han = 0, latin = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) continue;
            letters++;
            if ((cp >= 0xAC00 && cp <= 0xD7A3) || (cp >= 0x3131 && cp <= 0x318E)) hangul++;
            else if ((cp >= 0x3041 && cp <= 0x309F) || (cp >= 0x30A0 && cp <= 0x30FF)
                    || (cp >= 0x31F0 && cp <= 0x31FF) || (cp >= 0xFF66 && cp <= 0xFF9F)) kana++;
            else if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) han++;
            else if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN) latin++;
        }
        return new Counts(letters, hangul, kana, han, latin);
    }

    /** 번역 결과에 한국어가 아닌 글이 남아 있으면 true(재시도 대상). */
    static boolean needsRetry(String translated) {
        Counts c = count(translated);
        return hasBrokenWord(translated) || c.kana() > 0 || c.han() > MAX_HAN
                || (c.letters() > 0 && (double) c.latin() / c.letters() > MAX_LATIN_RATIO_RESULT);
    }

    /** 한글 음절 바로 뒤에 라틴 글자가 붙어 있으면 true. URL·이메일·백틱 코드는 보지 않는다. */
    static boolean hasBrokenWord(String text) {
        return HANGUL_THEN_LATIN.matcher(IGNORED.matcher(text).replaceAll(" ")).find();
    }

    /** 거의 순수 한국어인 원문이면 true(LLM 생략). 글자가 없으면 false. */
    static boolean isAlmostKorean(String text) {
        Counts c = count(text);
        return c.letters() > 0 && c.kana() == 0 && c.han() == 0
                && (double) c.latin() / c.letters() <= MAX_LATIN_RATIO_SKIP
                && c.hangul() * 2 >= c.letters();
    }
}
