package edu.nccu.moviefinder.service;

/**
 * 從查詢字串用到的文字猜出語言,決定要配哪一種語言的電影用語。
 *
 * 規則:
 * - 有平假名或片假名 → 日文(日文也用漢字,所以要先檢查假名);
 * - 有漢字 → 中文(第二輪查詢會加上英文的新關鍵字,例如「友情 bride wars」,仍然算中文);
 * - 其他情況看第一個字母:韓文、俄文(西里爾字母)、英文(拉丁字母)、其他文字;
 * - 沒有任何字母(例如只有 emoji 或數字)→ 英文。
 */
public enum QueryLanguage {
    ENGLISH, CHINESE, JAPANESE, KOREAN, RUSSIAN, OTHER;

    public static QueryLanguage of(String query) {
        boolean han = false;
        QueryLanguage first = null;
        for (int i = 0; i < query.length(); ) {
            int codePoint = query.codePointAt(i);
            i += Character.charCount(codePoint);
            Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
            if (script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA) {
                return JAPANESE;
            }
            if (script == Character.UnicodeScript.HAN) {
                han = true;
            }
            if (first == null && Character.isLetter(codePoint)) {
                first = switch (script) {
                    case HAN -> CHINESE;
                    case HANGUL -> KOREAN;
                    case CYRILLIC -> RUSSIAN;
                    case LATIN -> ENGLISH;
                    default -> OTHER;
                };
            }
        }
        if (han) {
            return CHINESE;
        }
        return first == null ? ENGLISH : first;
    }
}
