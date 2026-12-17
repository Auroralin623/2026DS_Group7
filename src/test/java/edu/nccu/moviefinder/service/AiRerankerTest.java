package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.nccu.moviefinder.model.WebPage;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AiRerankerTest {

    private final AiReranker reranker = new AiReranker("test-key", "rerank-v5.0-fast", 15);

    @Test
    void isEnabledOnlyWithAKey() {
        assertTrue(reranker.isEnabled());
        assertFalse(new AiReranker("", "m", 15).isEnabled());
        assertFalse(new AiReranker("  ", "m", 15).isEnabled());
        assertFalse(new AiReranker(null, "m", 15).isEnabled());
    }

    @Test
    void scoresComeBackInTheOrderTheDocumentsWereSent() throws IOException {
        // Cohere sorts results by relevance; index points back to the documents list
        String json = """
                {"results":[{"index":2,"relevance_score":0.9},
                            {"index":0,"relevance_score":0.4},
                            {"index":7,"relevance_score":0.8}]}
                """;
        assertArrayEquals(new double[] {0.4, 0.0, 0.9}, reranker.parse(json, 3), 1e-9);
    }

    @Test
    void badResponsesAreReportedAsIoErrors() {
        assertThrows(IOException.class, () -> reranker.parse("not json", 2));
        assertThrows(IOException.class, () -> reranker.parse("{\"message\":\"invalid api token\"}", 2));
    }

    @Test
    void requestNamesTheModelQueryAndDocuments() {
        Map<String, Object> body = reranker.requestBody("q", List.of("a", "b"));
        assertEquals("rerank-v5.0-fast", body.get("model"));
        assertEquals("q", body.get("query"));
        assertEquals(List.of("a", "b"), body.get("documents"));
    }

    @Test
    void theQueryAsksForFilmsAboutTheTopicInTheUsersLanguage() {
        assertEquals("以「攝護腺癌」為主題的電影:電影介紹、影評、紀錄片或片單",
                AiReranker.instruction(" 攝護腺癌 "));
        assertTrue(AiReranker.instruction("dogs").startsWith("Movies about dogs"));
    }

    @Test
    void documentHasTitleUrlSummaryAndTheStartOfTheText() {
        WordCounter.clearCache();
        String url = "https://example.com/film";
        WordCounter.rememberSearchEngineText(url, "A documentary\nabout cancer");
        WebPage page = new WebPage(url, "Slow Down", new WordCounter(url, "x".repeat(5000)));

        String doc = AiReranker.document(page);

        assertTrue(doc.startsWith("title: Slow Down\nurl: https://example.com/film\n"));
        assertTrue(doc.contains("summary: A documentary about cancer\n"));
        assertTrue(doc.contains("text: " + "x".repeat(AiReranker.MAX_TEXT_CHARS) + "\n"));
        assertFalse(doc.contains("x".repeat(AiReranker.MAX_TEXT_CHARS + 1)));
        WordCounter.clearCache();
    }

    @Test
    void scoreSendsOneRequestAndReadsTheReply() throws IOException {
        String[] sent = new String[1];
        AiReranker fake = new AiReranker("k", "m", 15) {
            @Override
            protected String post(String body) {
                sent[0] = body;
                return "{\"results\":[{\"index\":1,\"relevance_score\":0.7},{\"index\":0,\"relevance_score\":0.2}]}";
            }
        };
        List<WebPage> pages = List.of(
                new WebPage("https://a.example", "A", new WordCounter("https://a.example", "alpha")),
                new WebPage("https://b.example", "B", new WordCounter("https://b.example", "beta")));

        assertArrayEquals(new double[] {0.2, 0.7}, fake.score("dogs", pages), 1e-9);
        assertTrue(sent[0].contains("\"model\":\"m\""));
        assertTrue(sent[0].contains("title: B"));
    }

    @Test
    void errorMessagesExplainTheCommonCauses() {
        assertTrue(AiReranker.describeError(401).contains("COHERE_API_KEY"));
        assertTrue(AiReranker.describeError(429).contains("1,000"));
        assertTrue(AiReranker.describeError(500).contains("500"));
    }
}
