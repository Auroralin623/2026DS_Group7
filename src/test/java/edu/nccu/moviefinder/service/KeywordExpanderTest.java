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

    @Test
    void japaneseQueriesGetJapaneseMovieTerms() {
        assertEquals(List.of("ねこ 映画", "ねこの映画", "ねこ 映画 レビュー"), expander.expand("ねこ"));
        assertEquals("ネコ 映画", expander.expand("ネコ").get(0));
    }

    @Test
    void koreanQueriesGetKoreanMovieTerms() {
        assertEquals(List.of("고양이 영화", "고양이에 관한 영화", "고양이 영화 리뷰"), expander.expand("고양이"));
    }

    @Test
    void russianQueriesGetRussianMovieTerms() {
        assertEquals(List.of("кот фильм", "фильмы про кот", "кот фильм обзор"), expander.expand("кот"));
    }

    @Test
    void otherScriptsKeepTheQueryAsTyped() {
        // 沒有對應語言的文字(泰文、阿拉伯文…)至少要有一個原文查詢,否則只會搜到英文網頁
        assertTrue(expander.expand("แมว").contains("แมว"));
        assertTrue(expander.expand("قطة").contains("قطة"));
    }

    @Test
    void accentedAndCyrillicPagesGiveWholeWords() {
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("Amélie est un film. Amélie à Montmartre, Amélie Poulain."),
                page("Le fabuleux destin d'Amélie à Montmartre."),
                page("Amélie Poulain, Montmartre")), "paris");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertTrue(names.contains("amélie"), names.toString());
        assertFalse(names.contains("lie"), names.toString());

        List<String> russian = expander.deriveKeywords(List.of(
                page("кошка и собака, кошка дома"),
                page("кошка и собака"),
                page("собака кошка")), "кот").stream().map(Keyword::getName).toList();
        assertTrue(russian.contains("кошка"), russian.toString());
        assertTrue(russian.contains("собака"), russian.toString());
    }

    @Test
    void japaneseQueriesGetJapaneseRelatedKeywords() {
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("ねこの映画。猫好きにおすすめ。ジブリの猫の恩返し、ジブリ作品。"),
                page("おすすめのねこ映画:猫の恩返し、ジブリ。"),
                page("ジブリの猫の恩返しはねこ映画の名作。")), "ねこ");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertTrue(names.contains("ジブリ"), names.toString());
        for (String name : names) {
            assertFalse(name.contains("映画"), name);
            assertFalse(name.contains("の"), name);
        }
    }

    @Test
    void englishQueriesDoNotPickChineseRunsAsWords() {
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("chef 這是一段很長的中文 chef recipe"),
                page("chef 這是一段很長的中文 recipe"),
                page("chef 這是一段很長的中文")), "cooking");

        for (Keyword keyword : derived) {
            assertFalse(keyword.getName().contains("中文"), keyword.getName());
        }
    }

    @Test
    void emptyOrSymbolOnlyQueriesDoNotBreak() {
        assertTrue(expander.expand("😀").size() > 0);
        expander.deriveKeywords(List.of(page("anything")), "😀");
        expander.deriveKeywords(List.of(page("anything")), "");
    }

    @Test
    void koreanRelatedKeywordsLeaveOutTheQueryWithAParticle() {
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("고양이가 나오는 영화. 집사 이야기, 고양이를 사랑하는 집사"),
                page("고양이와 집사의 영화, 집사 추천"),
                page("고양이가 귀여운 영화 집사")), "고양이");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertTrue(names.contains("집사"), names.toString());
        for (String name : names) {
            assertFalse(name.contains("고양이"), name);
            assertFalse(name.equals("영화"), name);
        }
    }

    @Test
    void rareHanCharactersAreNeverCutInHalf() {
        // 𠀋 是 CJK 擴充 B 區的字,佔兩個 char;切 n-gram 時不能只拿到其中一半
        String text = "\uD840\uDC0B閨密青春";
        for (String gram : expander.countChineseGrams(text, List.of(), KeywordExpander.HAN_RUN).keySet()) {
            assertFalse(Character.isLowSurrogate(gram.charAt(0)), gram);
            assertFalse(Character.isHighSurrogate(gram.charAt(gram.length() - 1)), gram);
        }
    }

    @Test
    void katakanaWordsAreKeptWholeAndMatchTheHiraganaQuery() {
        // 真實搜尋「ねこ」時得到 リー、ター(ストーリー、キャラクター 的片段)和 ネコ(搜尋字本身)
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("ネコのストーリー、カテゴリー、ギャラリー。キャラクター、センター、ネコ。ジブリ"),
                page("ストーリー カテゴリー ギャラリー キャラクター センター ツイッター ネコ ネコ ジブリ"),
                page("ネコ ネコ ストーリー カテゴリー メモリー キャラクター センター ジブリ")), "ねこ");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertFalse(names.contains("リー"), names.toString());
        assertFalse(names.contains("ター"), names.toString());
        assertFalse(names.contains("ネコ"), names.toString());
        assertTrue(names.contains("ジブリ"), names.toString());
    }

    @Test
    void koreanFunctionWordsAreNotRelatedKeywords() {
        // 真實搜尋「고양이」時得到 다른(其他)、대한(關於)、가장(最)
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("다른 영화 대한 이야기 가장 좋은 집사 다른 대한 가장"),
                page("다른 대한 가장 집사"),
                page("다른 대한 가장 집사")), "고양이");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertTrue(names.contains("집사"), names.toString());
        for (String functionWord : List.of("다른", "대한", "가장")) {
            assertFalse(names.contains(functionWord), names.toString());
        }
    }

    @Test
    void koreanParticlesAreStrippedAndCommonFormsIgnored() {
        // 真實搜尋「고양이」第二次得到 아니라(不是)、나오는(出現的)、하지만(但是)
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("아니라 나오는 하지만 집사는 아니라 나오는 하지만"),
                page("아니라 나오는 하지만 집사가"),
                page("아니라 나오는 하지만 집사를")), "고양이");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertEquals(List.of("집사"), names);
    }

    @Test
    void russianInflectedFormsOfTheQueryAreTheQuery() {
        // 真實搜尋「кот」得到 кота(кот 的屬格)
        List<Keyword> derived = expander.deriveKeywords(List.of(
                page("кота коту котом коты котов кошка"),
                page("кота котом кошка"),
                page("кота коты кошка")), "кот");

        List<String> names = derived.stream().map(Keyword::getName).toList();
        assertEquals(List.of("кошка"), names);
    }
}
