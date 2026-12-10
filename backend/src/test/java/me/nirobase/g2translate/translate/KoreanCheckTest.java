package me.nirobase.g2translate.translate;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KoreanCheckTest {
    @Test
    void 순수_한국어는_통과한다() {
        assertThat(KoreanCheck.needsRetry("오늘은 날씨가 좋아서 산책을 했어요.")).isFalse();
        assertThat(KoreanCheck.isAlmostKorean("오늘은 날씨가 좋아서 산책을 했어요.")).isTrue();
    }

    @Test
    void 가나가_하나라도_있으면_재시도_대상() {
        assertThat(KoreanCheck.needsRetry("내일은 あ 회의입니다")).isTrue();
        assertThat(KoreanCheck.needsRetry("내일은 カ 회의입니다")).isTrue();
    }

    @Test
    void 한자는_3자부터_재시도_대상() {
        assertThat(KoreanCheck.needsRetry("대한민국(大韓) 정부는 발표했다")).isFalse();
        assertThat(KoreanCheck.needsRetry("대한민국(大韓民) 정부는 발표했다")).isTrue();
    }

    @Test
    void 라틴_글자_비율이_30퍼센트를_넘으면_재시도_대상() {
        assertThat(KoreanCheck.needsRetry("이것은 정말로 중요한 회의 meeting 입니다 그렇습니다")).isFalse();
        assertThat(KoreanCheck.needsRetry("회의 tomorrow morning at nine")).isTrue();
    }

    @Test
    void 한글_뒤에_라틴_글자가_붙은_깨진_단어는_재시도_대상() {
        assertThat(KoreanCheck.hasBrokenWord("가나다abc 라마바")).isTrue();
        assertThat(KoreanCheck.needsRetry("가나다라마바사 아자차카abc 타파하 가나다라마바사")).isTrue();
        assertThat(KoreanCheck.hasBrokenWord("API를 호출합니다")).isFalse();
        assertThat(KoreanCheck.hasBrokenWord("가나다 라마바 (사아자, 차카타)")).isFalse();
        assertThat(KoreanCheck.hasBrokenWord("주소는 https://example.com/a가b 입니다")).isFalse();
    }

    @Test
    void URL_이메일_백틱_코드는_세지_않는다() {
        assertThat(KoreanCheck.needsRetry("https://example.com/path 을 열고 `npm run build` 를 실행하세요"))
                .isFalse();
        assertThat(KoreanCheck.needsRetry("문의는 someone@example.com 으로 보내 주세요")).isFalse();
    }

    @Test
    void 건너뛰기는_거의_순수_한국어일_때만() {
        assertThat(KoreanCheck.isAlmostKorean("오늘은 정말 天気がいい です")).isFalse();
        assertThat(KoreanCheck.isAlmostKorean("오늘은 정말 天氣 です")).isFalse();
        assertThat(KoreanCheck.isAlmostKorean("한국어 hello world meeting")).isFalse(); // 라틴 20% 초과
        assertThat(KoreanCheck.isAlmostKorean("이미 한국어로 쓴 글입니다 OK")).isTrue();
        assertThat(KoreanCheck.isAlmostKorean("12345 !!!")).isFalse();
    }
}
