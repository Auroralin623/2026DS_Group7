package edu.nccu.moviefinder.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.nccu.moviefinder.service.WordCounter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WebTreeTest {

    private static KeywordList keywords() {
        KeywordList kws = new KeywordList();
        kws.add(new Keyword("movie", 1));
        return kws;
    }

    /** 在 keywords() 下分數剛好是 score 的節點:log2(1 + hits) = score,所以 hits = 2^score - 1。 */
    private static WebNode node(String url, int score) {
        String content = "movie ".repeat((1 << score) - 1);
        return new WebNode(new WebPage(url, url, new WordCounter(url, content)));
    }

    @Test
    void rootAddsDiscountedChildScores() {
        WebNode root = node("https://a.example/", 10);
        root.addChild(node("https://a.example/1", 4));
        root.addChild(node("https://a.example/2", 2));
        WebTree tree = new WebTree(root);

        tree.setPostOrderScore(keywords());

        assertEquals(10 + 0.5 * (4 + 2), tree.getTotalScore());
    }

    @Test
    void childrenAreScoredBeforeTheirParents() {
        WebNode root = node("https://a.example/", 1);
        WebNode child = node("https://a.example/1", 2);
        child.addChild(node("https://a.example/1/1", 4));
        root.addChild(child);
        WebTree tree = new WebTree(root);

        tree.setPostOrderScore(keywords());

        // 孫節點 4 分,但最多只算到子節點自己的 2 分;子節點 3 分,最多只算到根節點自己的 1 分
        assertEquals(2 + 0.5 * 2, child.getNodeScore());
        assertEquals(1 + 0.5 * 1, tree.getTotalScore());
    }

    @Test
    void depthCountsEdgesFromTheRoot() {
        WebNode root = node("https://a.example/", 0);
        WebNode child = node("https://a.example/1", 0);
        root.addChild(child);

        assertTrue(root.isRoot());
        assertEquals(0, root.getDepth());
        assertEquals(1, child.getDepth());
    }

    @Test
    void aFailedPageScoresZeroWithoutStoppingTheTree() {
        WordCounter broken = new WordCounter("https://a.example/broken") {
            @Override
            public String fetchContent() throws IOException {
                throw new IOException("HTTP 404");
            }
        };
        WebNode root = node("https://a.example/", 6);
        root.addChild(new WebNode(new WebPage("https://a.example/broken", "broken", broken)));
        WebTree tree = new WebTree(root);

        tree.setPostOrderScore(keywords());

        assertEquals(6, tree.getTotalScore());
    }

    private static double titleFactorOf(String title) {
        return WebTree.titleFactor(new WebPage("https://a.example/", title,
                new WordCounter("https://a.example/", "")));
    }

    @Test
    void filmTitlesMultiplyTheWholeSiteScore() {
        WebNode root = new WebNode(new WebPage("https://a.example/", "攝護腺癌紀錄片《慢慢來》入選電影節",
                new WordCounter("https://a.example/", "movie ".repeat(3))));
        root.addChild(node("https://a.example/1", 1));
        WebTree tree = new WebTree(root);

        tree.setPostOrderScore(keywords());

        assertEquals(WebTree.TITLE_FILM_FACTOR, tree.getTitleFactor());
        assertEquals((2 + 0.5 * 1) * WebTree.TITLE_FILM_FACTOR, tree.getTotalScore(), 1e-9);
    }

    @Test
    void titleFactorRecognisesFilmWordsOnly() {
        assertEquals(WebTree.TITLE_FILM_FACTOR, titleFactorOf("The Best Movies About Cooking"));
        assertEquals(WebTree.TITLE_FILM_FACTOR, titleFactorOf("What's Cooking? (film)"));
        assertEquals(WebTree.TITLE_FILM_FACTOR, titleFactorOf("友情 電影 影評"));
        assertEquals(1.0, titleFactorOf("「攝護腺癌」相關新聞 | CTWANT"));
        // 《》和「導演」也用在書、節目和一般新聞,不算
        assertEquals(1.0, titleFactorOf("《搭錯車》導演驚爆罹癌"));
        // 英文要是完整的字,Moviepass 這種只是字的一部分不算
        assertEquals(1.0, titleFactorOf("Moviepass shares fall"));
        // 標題就是網址時無從判斷
        assertEquals(1.0, WebTree.titleFactor(new WebPage("https://movie.example/", "https://movie.example/",
                new WordCounter("https://movie.example/", ""))));
    }

    @Test
    void eulerPrintShowsIndentedNodesWithCounts() {
        WebNode root = node("https://a.example/", 3);
        root.addChild(node("https://a.example/1", 1));
        WebTree tree = new WebTree(root);
        tree.setPostOrderScore(keywords());

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream original = System.out;
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            tree.eulerPrintTree();
        } finally {
            System.setOut(original);
        }

        String[] lines = captured.toString(StandardCharsets.UTF_8).split("\\R");
        assertEquals(2, lines.length);
        assertTrue(lines[0].contains("https://a.example/"));
        assertTrue(lines[0].contains("score=3.5"));
        assertTrue(lines[0].contains("movie=7"));
        assertTrue(lines[1].startsWith("  https://a.example/1"));
        assertTrue(lines[1].contains("score=1.0"));
        assertTrue(lines[1].contains("movie=1"));
    }
}
