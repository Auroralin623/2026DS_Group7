
package edu.nccu.moviefinder.service;

import edu.nccu.moviefinder.model.Keyword;
import edu.nccu.moviefinder.model.KeywordList;
import edu.nccu.moviefinder.model.WebNode;
import edu.nccu.moviefinder.model.WebPage;
import edu.nccu.moviefinder.model.WebTree;

import java.util.HashMap;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SearchServiceBreakdownTest {

    @Test
    void breakdownAddsUpToTotalScore() {

        SearchService service =
                new SearchService(null, null, null, null, null);

        KeywordList kws = new KeywordList();
        kws.add(new Keyword("movie", 5));
        kws.add(new Keyword("review", 2));

        WebPage rootPage = new WebPage(
                "https://example.com",
                "Root",
                new WordCounter(
                        "https://example.com",
                        "movie movie movie review"));

        WebPage childPage = new WebPage(
                "https://example.com/sub",
                "Child",
                new WordCounter(
                        "https://example.com/sub",
                        "movie review review review"));

        WebNode root = new WebNode(rootPage);
        root.addChild(new WebNode(childPage));

        WebTree tree = new WebTree(root);
        tree.setPostOrderScore(kws);

        HashMap<String, Double> breakdown =
                service.calculateBreakdown(tree, kws);

        assertEquals(12.5, breakdown.get("movie"), 1e-9);
        assertEquals(4.0, breakdown.get("review"), 1e-9);

        double sum = breakdown.values().stream()
                .mapToDouble(Double::doubleValue)
                .sum();

        assertEquals(16.5, tree.getTotalScore(), 1e-9);
        assertEquals(tree.getTotalScore(), sum, 1e-9);
    }

@Test
void breakdownHandlesNegativeWeightsAndDeepNodes() {

    SearchService service =
            new SearchService(null, null, null, null, null);

    KeywordList kws = new KeywordList();
    kws.add(new Keyword("movie", 5));
    kws.add(new Keyword("ticket", -2));

    WebNode root = new WebNode(new WebPage(
            "https://example.com", "Root",
            new WordCounter("https://example.com",
                    "movie ticket")));

    WebNode child = new WebNode(new WebPage(
            "https://example.com/sub", "Child",
            new WordCounter("https://example.com/sub",
                    "movie movie movie ticket")));

    WebNode grandchild = new WebNode(new WebPage(
            "https://example.com/deep", "Grandchild",
            new WordCounter("https://example.com/deep",
                    "movie ticket ticket ticket")));

    root.addChild(child);
    child.addChild(grandchild);

    WebTree tree = new WebTree(root);
    tree.setPostOrderScore(kws);

    HashMap<String, Double> breakdown =
            service.calculateBreakdown(tree, kws);

    // 根節點 3 分、子節點(含孫節點)8.5 分。子節點最多只算到根節點的 3 分,
    // 所以它底下每個關鍵字的貢獻都乘上 3 / 8.5。
    double share = 3.0 / 8.5;
    assertEquals(5 + 0.5 * share * 12.5, breakdown.get("movie"), 1e-9);
    assertEquals(-2 + 0.5 * share * -4.0, breakdown.get("ticket"), 1e-9);

    double sum = breakdown.values().stream()
            .mapToDouble(Double::doubleValue)
            .sum();

    assertEquals(4.5, tree.getTotalScore(), 1e-9);
    assertEquals(tree.getTotalScore(), sum, 1e-9);
}

@Test
void breakdownIncludesTheTitleFactor() {
    SearchService service =
            new SearchService(null, null, null, null, null);

    KeywordList kws = new KeywordList();
    kws.add(new Keyword("movie", 5));
    kws.add(new Keyword("review", 2));

    WebNode root = new WebNode(new WebPage(
            "https://example.com", "Best Cat Movies",
            new WordCounter("https://example.com", "movie review")));
    root.addChild(new WebNode(new WebPage(
            "https://example.com/sub", "https://example.com/sub",
            new WordCounter("https://example.com/sub", "movie"))));

    WebTree tree = new WebTree(root);
    tree.setPostOrderScore(kws);

    HashMap<String, Double> breakdown =
            service.calculateBreakdown(tree, kws);

    double factor = WebTree.TITLE_FILM_FACTOR;
    assertEquals((5 + 0.5 * 5) * factor, breakdown.get("movie"), 1e-9);
    assertEquals(2 * factor, breakdown.get("review"), 1e-9);

    double sum = breakdown.values().stream()
            .mapToDouble(Double::doubleValue)
            .sum();
    assertEquals(tree.getTotalScore(), sum, 1e-9);
}

}
