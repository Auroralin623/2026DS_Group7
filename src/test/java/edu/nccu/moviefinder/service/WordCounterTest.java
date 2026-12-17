package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class WordCounterTest {

    @Test
    void canonicalAddressIsReadFromThePage() {
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(
                "<html><head><link rel=\"canonical\" href=\"/wiki/%E7%8C%AB\"></head><body>x</body></html>",
                "https://zh.wikipedia.org/zh-tw/%E8%B2%93");
        assertEquals("https://zh.wikipedia.org/wiki/%E7%8C%AB", WordCounter.canonicalUrlIn(doc));
        assertEquals(null, WordCounter.canonicalUrlIn(org.jsoup.Jsoup.parse("<p>no link</p>", "https://a.example/")));
    }

    private static int count(String content, String keyword) throws IOException {
        return new WordCounter("https://example.com", content).countKeyword(keyword);
    }

    @Test
    void countsCaseInsensitively() throws IOException {
        assertEquals(3, count("movie Movie MOVIE", "movie"));
    }

    @Test
    void countsChineseKeywords() throws IOException {
        assertEquals(2, count("這部電影是好電影", "電影"));
    }

    @Test
    void returnsZeroWhenAbsentOrEmpty() throws IOException {
        assertEquals(0, count("a film", "movie"));
        assertEquals(0, count("a film", ""));
        assertEquals(0, count("", "movie"));
    }

    @Test
    void doesNotCountEnglishKeywordsInsideLongerWords() throws IOException {
        assertEquals(1, count("category education cat", "cat"));
        assertEquals(1, count("email said AI main", "AI"));
    }

    @Test
    void wholeWordMatchingAcceptsPunctuationAndKeepsChineseWorking() throws IOException {
        assertEquals(2, count("A cat, a (cat).", "cat"));
        assertEquals(2, count("這部電影是好電影", "電影"));
    }

    @Test
    void aFailedUrlIsSkippedOnlyForAWhile() {
        WordCounter.clearCache();
        String url = "https://slow.example/page";
        long failedAt = 1_000_000L;

        assertFalse(WordCounter.failedRecently(url, failedAt));

        WordCounter.rememberFailure(url, failedAt);

        assertTrue(WordCounter.failedRecently(url, failedAt + 1));
        assertTrue(WordCounter.failedRecently(url, failedAt + WordCounter.FAILURE_MEMORY_MS - 1));
        // 時間過了就可以再試一次
        assertFalse(WordCounter.failedRecently(url, failedAt + WordCounter.FAILURE_MEMORY_MS));
        WordCounter.clearCache();
    }

    @Test
    void hyphenatedAndAccentedWordsIgnoreCase() throws IOException {
        assertEquals(2, count("Spider-Man returns. I love spider-man.", "spider-man"));
        assertEquals(1, count("Amélie is a French film", "amélie"));
        assertEquals(2, count("友情是什麼?這就是友情。", "友情"));
    }

    @Test
    void spacedLanguagesMatchWholeWordsOnly() throws IOException {
        // кот = cat, котлета = cutlet
        assertEquals(1, count("Кот и котлета", "кот"));
        assertEquals(1, count("Amélie, amélies", "amélie"));
    }

    @Test
    void koreanAndJapaneseMatchInsideLongerRuns() throws IOException {
        // 韓文的助詞直接接在名詞後面(고양이가),日文沒有空格,都不能要求完整單字
        assertEquals(2, count("고양이가 좋아. 고양이 영화", "고양이"));
        assertEquals(2, count("猫の映画とねこ映画、猫が好き", "猫"));
        assertEquals(2, count("ねこの映画、ねこ", "ねこ"));
    }

    @Test
    void englishNextToChineseStillCounts() throws IOException {
        assertEquals(1, count("我的cat很可愛", "cat"));
    }

    @Test
    void fullWidthAndDecomposedTextMatchTheirUsualForm() throws IOException {
        assertEquals(1, count("ｃａｔ lovers", "cat"));
        assertEquals(1, count("cat lovers", "ｃａｔ"));
        // e 加上結合用的重音符號(U+0301),看起來和 é 一樣
        assertEquals(1, count("Ame\u0301lie is French", "amélie"));
    }

    @Test
    void lettersOutsideTheBasicPlaneAreWordCharacters() throws IOException {
        // 𐌰 是哥德字母,佔兩個 char(surrogate pair),緊接在前面時 cat 不是完整單字
        assertEquals(0, count("\uD800\uDF30cat", "cat"));
        assertEquals(1, count("😀cat😀", "cat"));
    }
    @Test
    void searchEngineTextIsUsedOnlyWhenThePageTextIsMissingOrTooShort() {
        WordCounter.clearCache();
        String url = "https://js-only.example/";
        String longText = "film review ".repeat(50);
        WordCounter.rememberSearchEngineText(url, longText);

        assertEquals(longText, WordCounter.searchEngineTextFor(url, null));
        assertEquals(longText, WordCounter.searchEngineTextFor(url, "Please enable JavaScript"));
        // Jsoup 讀到的內文夠長時照常使用
        assertNull(WordCounter.searchEngineTextFor(url, "x".repeat(WordCounter.MIN_PAGE_TEXT_LENGTH)));
        // 沒有搜尋引擎內文的網址(例如子網頁)
        assertNull(WordCounter.searchEngineTextFor("https://other.example/", null));
        WordCounter.clearCache();
    }

    @Test
    void unreachablePagesFallBackToTheSearchEngineText() throws IOException {
        WordCounter.clearCache();
        // port 1 沒有服務,連線會立刻被拒絕,不會連到外網
        String url = "http://127.0.0.1:1/page";
        WordCounter.rememberSearchEngineText(url, "a cat movie review");

        WordCounter counter = new WordCounter(url);
        assertEquals("a cat movie review", counter.getContent());
        assertEquals(1, counter.countKeyword("cat"));
        WordCounter.clearCache();
    }
}
