package edu.nccu.moviefinder.service;

import java.text.Normalizer;

/**
 * 判斷文字屬於哪種書寫系統,以及把外觀相同、編碼不同的文字統一。
 * 查詢字串、網頁內文、關鍵字都經過同一套規則,比對時才不會因為編碼不同而對不上。
 */
public final class TextScripts {

    private TextScripts() {
    }

    /**
     * NFKC 正規化:全形 ｃａｔ → cat、e + 結合重音符號 → é、全形空白 → 半形空白。
     * 使用者從不同輸入法或網頁複製的字,看起來一樣,這樣處理後才會被當成同一個字。
     */
    public static String normalize(String text) {
        if (text == null) {
            return null;
        }
        return Normalizer.normalize(text, Normalizer.Form.NFKC);
    }

    /**
     * 這個字所屬的文字,關鍵字不必是完整單字也算出現:
     * 中文、日文、泰文等沒有空格分詞;韓文的助詞直接接在名詞後面(고양이가)。
     */
    public static boolean matchesInsideWords(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return switch (script) {
            case HAN, HIRAGANA, KATAKANA, HANGUL, THAI, LAO, KHMER, MYANMAR, TIBETAN -> true;
            default -> false;
        };
    }

    /** 文字裡是否有任何一個字屬於 matchesInsideWords 的文字。 */
    public static boolean anyMatchesInsideWords(String text) {
        return text.codePoints().anyMatch(TextScripts::matchesInsideWords);
    }

    /** 屬於用空格分詞的文字(英文、法文、俄文…)的字母或數字;用來判斷單字的邊界。 */
    public static boolean isSpacedWordCharacter(int codePoint) {
        if (matchesInsideWords(codePoint)) {
            return false;
        }
        return Character.isLetterOrDigit(codePoint)
                || Character.getType(codePoint) == Character.NON_SPACING_MARK;
    }
}
