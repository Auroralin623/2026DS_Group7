package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import edu.nccu.moviefinder.model.SearchResult;
import edu.nccu.moviefinder.model.WebNode;
import edu.nccu.moviefinder.model.WebPage;
import edu.nccu.moviefinder.model.WebTree;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchServiceRerankTest {

    /** 依關鍵字排好的結果:title 是 a、b、c…,分數遞減。 */
    private static ArrayList<SearchResult> keywordRanking(String... titles) {
        ArrayList<SearchResult> results = new ArrayList<>();
        for (int i = 0; i < titles.length; i++) {
            String url = "https://" + titles[i] + ".example";
            WebTree tree = new WebTree(new WebNode(new WebPage(url, titles[i], new WordCounter(url, titles[i]))));
            results.add(new SearchResult(i + 1, titles[i], url, 100 - i, new HashMap<>(), tree));
        }
        return results;
    }

    private static AiReranker fakeReranker(int topN, double... scores) {
        return new AiReranker("k", "m", topN) {
            @Override
            public double[] score(String query, List<WebPage> pages) {
                assertEquals(Math.min(topN, scores.length), pages.size());
                return java.util.Arrays.copyOf(scores, pages.size());
            }
        };
    }

    private static SearchService serviceWith(AiReranker reranker) {
        SearchService service = new SearchService(null, null, null, null, new Ranker());
        service.setReranker(reranker);
        return service;
    }

    private static List<String> titles(List<SearchResult> results) {
        return results.stream().map(SearchResult::getTitle).toList();
    }

    @Test
    void topResultsAreReorderedByAiRelevanceAndKeepTheirKeywordRank() {
        SearchService service = serviceWith(fakeReranker(3, 0.1, 0.2, 0.9));

        List<SearchResult> out = service.rerankWithAi("q", keywordRanking("a", "b", "c", "d"));

        assertEquals(List.of("c", "b", "a", "d"), titles(out));
        assertEquals(List.of(1, 2, 3, 4), out.stream().map(SearchResult::getRank).toList());
        assertEquals(List.of(3, 2, 1, 4), out.stream().map(SearchResult::getKeywordRank).toList());
        assertEquals(0.9, out.get(0).getAiScore(), 1e-9);
        // 只送前 3 名給 AI,第 4 名照關鍵字名次接在後面,沒有 AI 分數
        assertNull(out.get(3).getAiScore());
    }

    @Test
    void equalAiScoresKeepTheKeywordOrder() {
        SearchService service = serviceWith(fakeReranker(5, 0.5, 0.5, 0.5));

        assertEquals(List.of("a", "b", "c"), titles(service.rerankWithAi("q", keywordRanking("a", "b", "c"))));
    }

    @Test
    void withoutAKeyTheKeywordRankingIsReturnedUnchanged() {
        SearchService service = serviceWith(new AiReranker("", "m", 15));
        ArrayList<SearchResult> results = keywordRanking("a", "b");

        assertSame(results, service.rerankWithAi("q", results));
        assertSame(results, new SearchService(null, null, null, null, new Ranker()).rerankWithAi("q", results));
    }

    @Test
    void aFailedAiCallFallsBackToTheKeywordRanking() {
        SearchService service = serviceWith(new AiReranker("k", "m", 15) {
            @Override
            public double[] score(String query, List<WebPage> pages) throws IOException {
                throw new IOException("Too many Cohere requests (HTTP 429).");
            }
        });
        ArrayList<SearchResult> results = keywordRanking("a", "b");

        assertSame(results, service.rerankWithAi("q", results));
    }
}
