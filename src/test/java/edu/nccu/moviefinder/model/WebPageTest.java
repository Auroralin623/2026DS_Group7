package edu.nccu.moviefinder.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.nccu.moviefinder.service.WordCounter;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class WebPageTest {

    @Test
    void scoresKeywordsAndRecordsTheirCounts() throws IOException {
        WebPage page = new WebPage("https://example.com", "Example",
                new WordCounter("https://example.com", "movie movie movie cat"));
        KeywordList keywords = new KeywordList();
        keywords.add(new Keyword("movie", 2));
        keywords.add(new Keyword("cat", -1));

        page.setScore(keywords);

        // movie 出現 3 次 = 2 × log2(4) = 4;cat 出現 1 次 = -1 × log2(2) = -1
        assertEquals(3.0, page.getScore(), 1e-9);
        assertEquals(3, page.getCounts().get("movie"));
        assertEquals(1, page.getCounts().get("cat"));
    }

    @Test
    void scoringAgainDoesNotAccumulatePreviousResults() throws IOException {
        WebPage page = new WebPage("https://example.com", "Example",
                new WordCounter("https://example.com", "movie movie movie"));
        KeywordList keywords = new KeywordList();
        keywords.add(new Keyword("movie", 2));

        page.setScore(keywords);
        page.setScore(keywords);

        assertEquals(4.0, page.getScore(), 1e-9);
        assertEquals(3, page.getCounts().get("movie"));
    }

    @Test
    void repeatingAKeywordAddsLessAndLess() {
        assertEquals(0.0, WebPage.termScore(0, 5), 1e-9);
        assertEquals(5.0, WebPage.termScore(1, 5), 1e-9);
        assertEquals(15.0, WebPage.termScore(7, 5), 1e-9);
        // 63 次只有 7 次的 2 倍,不是 9 倍
        assertEquals(30.0, WebPage.termScore(63, 5), 1e-9);
        assertEquals(-2.0, WebPage.termScore(3, -1), 1e-9);
    }

    @Test
    void nullKeywordsResetScoreAndCounts() throws IOException {
        WebPage page = new WebPage("https://example.com", "Example",
                new WordCounter("https://example.com", "movie"));
        KeywordList keywords = new KeywordList();
        keywords.add(new Keyword("movie", 2));
        page.setScore(keywords);

        page.setScore(null);

        assertEquals(0.0, page.getScore());
        assertTrue(page.getCounts().isEmpty());
    }
}
