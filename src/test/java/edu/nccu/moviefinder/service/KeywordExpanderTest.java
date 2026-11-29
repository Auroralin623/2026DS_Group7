package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.nccu.moviefinder.model.Keyword;
import edu.nccu.moviefinder.model.KeywordList;
import edu.nccu.moviefinder.model.WebPage;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class KeywordExpanderTest {
    private final KeywordExpander expander = new KeywordExpander();

    private static WebPage page(String content) {
        return new WebPage(
                "https://example.com",
                "t",
                new WordCounter("https://example.com", content));
    }

    @Test
    void chineseQueriesGetChineseMovieTerms() {
        assertEquals(List.of("友情 電影", "關於友情的電影", "友情 電影 影評"), expander.expand("友情"));
        // 第二輪會帶著英文的新關鍵字,只要有中文字就仍然用中文的電影用語
        assertEquals("友情 bride wars 電影", expander.expand("友情 bride wars").get(0));
    }

    @Test
    void expandAddsMovieContextTerms() {
        assertEquals(List.of("cat movie", "movies about cat", "cat movie review"), expander.expand("cat"));
    }

    @Test
    void derivesTermsSharedByTopPages() {
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("the chef cooks in the kitchen, chef recipe"),
                page("a chef and the recipe for cooking"),
                page("the chef loves cooking a recipe")), "cooking");

        assertTrue(derived.stream().anyMatch(k -> k.getName().equalsIgnoreCase("chef")));
    }

    @Test
    void excludesStopwordsAndTheOriginalQuery() {
        List<Keyword> derived = expander.deriveKeywords(
                List.of(page("the movie about cooking and the chef"), page("the film about cooking")),
                "cooking");

        for (Keyword keyword : derived) {
            assertFalse(List.of("the", "movie", "film", "cooking", "about")
                    .contains(keyword.getName().toLowerCase()));
        }
    }

    @Test
    void derivedWeightsStayBelowTheUserWeight() {
        List<Keyword> derived = expander.deriveKeywords(
                List.of(page("chef chef chef recipe recipe")), "cooking");

        assertFalse(derived.isEmpty());
        for (Keyword keyword : derived) {
            assertTrue(keyword.getWeight() > 0 && keyword.getWeight() < KeywordList.USER_WEIGHT);
        }
    }

    @Test
    void skipsPagesThatCannotBeFetched() {
        WordCounter broken = new WordCounter("https://broken.example") {
            @Override
            public String fetchContent() throws IOException {
                throw new IOException("HTTP 500");
            }
        };

        assertTrue(expander.deriveKeywords(
                List.of(new WebPage("https://broken.example", "t", broken)), "cat").isEmpty());
    }

    @Test
    void filtersLowValueTermsObservedInRealSearch() {

    List<Keyword> derived = expander.deriveKeywords(
        List.of(page(
            "nolan nolan cobb cobb director director "
            + "like like member members one one"
        )),
        "Inception"
    );

    // Important movie-related terms should remain.
    assertTrue(derived.stream()
        .anyMatch(k -> k.getName().equalsIgnoreCase("nolan")));

    assertTrue(derived.stream()
        .anyMatch(k -> k.getName().equalsIgnoreCase("cobb")));

    // Low-value terms should be filtered out.
    assertFalse(derived.stream().anyMatch(k ->
        k.getName().equalsIgnoreCase("like")
        || k.getName().equalsIgnoreCase("member")
        || k.getName().equalsIgnoreCase("members")
        || k.getName().equalsIgnoreCase("one")
    ));
}

@Test
void leavesOutOtherFormsOfTheQueryAndVeryShortWords() {

    List<Keyword> derived = expander.deriveKeywords(
        List.of(page(
            "animal animal animal us us us new new new "
            + "wildlife wildlife documentary"
        )),
        "animals"
    );

    assertTrue(derived.stream()
        .anyMatch(k -> k.getName().equals("wildlife")));

    assertFalse(derived.stream().anyMatch(k ->
        k.getName().equals("animal")
        || k.getName().equals("us")
        || k.getName().equals("new")
    ));
}

@Test
void queryFormsCoverCommonPlurals() {
    assertTrue(KeywordExpander.singularAndPluralForms("cat").contains("cats"));
    assertTrue(KeywordExpander.singularAndPluralForms("animals").contains("animal"));
    assertTrue(KeywordExpander.singularAndPluralForms("family").contains("families"));
    assertTrue(KeywordExpander.singularAndPluralForms("stories").contains("story"));
}

@Test
void limitsDerivedKeywordsToThreePerRound() {

    List<Keyword> derived = expander.deriveKeywords(
        List.of(page(
            "director screenplay cinematography soundtrack "
            + "editing producer composer"
        )),
        "Inception"
    );

    assertEquals(3, derived.size());
}

    @Test
    void aSitesOwnNameIsNotARelatedKeyword() {
        assertEquals(java.util.Set.of("www", "elle", "com"), KeywordExpander.hostWords("https://www.elle.com/tw/movies"));
        assertTrue(KeywordExpander.hostWords("not a url").isEmpty());
        assertTrue(KeywordExpander.hostWords(null).isEmpty());
    }

    @Test
    void chineseQueriesGetChineseRelatedKeywords() {
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("這部電影描寫兩個好朋友的友情。好朋友一起旅行,好朋友互相扶持,閨密之間的友情很動人。"),
                page("十部友情電影推薦:閨密、好朋友、青春。好朋友的故事總是讓人感動,閨密電影也很受歡迎。"),
                page("Best friendship movies. 好朋友 and 閨密 are the heart of these films.")),
                "友情");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertTrue(names.contains("好朋友"), names.toString());
        assertTrue(names.contains("閨密"), names.toString());
        // 不是詞的片段(好朋、朋友的)、搜尋字本身、電影用語都不該出現
        for (String name : names) {
            assertFalse(name.contains("友情"), name);
            assertFalse(name.contains("電影"), name);
            assertFalse(name.contains("的"), name);
            assertFalse(name.equals("好朋"), name);
        }
        for (Keyword keyword : derived) {
            assertTrue(keyword.getWeight() > 0 && keyword.getWeight() < KeywordList.USER_WEIGHT);
        }
    }

    @Test
    void chineseKeywordsNeedMoreThanOnePageToAgree() {
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("友情 咖啡廳 咖啡廳 咖啡廳 咖啡廳 咖啡廳"),
                page("友情 閨密 青春"),
                page("友情 閨密 青春")),
                "友情");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertFalse(names.contains("咖啡廳"), names.toString());
        assertTrue(names.contains("閨密"), names.toString());
    }
}
