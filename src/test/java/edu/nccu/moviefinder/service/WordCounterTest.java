package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class WordCounterTest {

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
}
