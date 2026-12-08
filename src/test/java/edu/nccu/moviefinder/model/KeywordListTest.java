package edu.nccu.moviefinder.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class KeywordListTest {

    @Test
    void userTermsComeFirstWithTheHighestWeight() {
        KeywordList kws = KeywordList.defaultsFor("cat food");

        assertEquals("cat", kws.getList().get(0).getName());
        assertEquals("food", kws.getList().get(1).getName());
        assertEquals(KeywordList.USER_WEIGHT, kws.getList().get(0).getWeight());
        for (Keyword k : kws.getList().subList(2, kws.getList().size())) {
            assertTrue(k.getWeight() < KeywordList.USER_WEIGHT, k + " must stay below the user weight");
        }
    }

    @Test
    void loadsNegativeNoiseKeywords() {
        assertTrue(KeywordList.defaultsFor("cat").getList().stream().anyMatch(k -> k.getWeight() < 0));
    }

    @Test
    void fillerWordsAreNotScoredAsUserKeywords() {
        assertEquals(List.of("best", "dogs"), KeywordList.userTerms("The best movies about dogs"));
        assertEquals(List.of("lord", "rings"), KeywordList.userTerms("the lord of the rings"));
        assertEquals(List.of("友情"), KeywordList.userTerms("友情 電影"));
    }

    @Test
    void punctuationCaseAndRepeatsAreCleanedUp() {
        assertEquals(List.of("cats"), KeywordList.userTerms("  Cats!  cats "));
        assertEquals(List.of("spider-man"), KeywordList.userTerms("\"Spider-Man\""));
        assertEquals(List.of("友情"), KeywordList.userTerms("「友情」"));
    }

    @Test
    void aQueryOfOnlyFillerWordsKeepsItsWords() {
        assertEquals(List.of("the", "movie"), KeywordList.userTerms("the movie"));
        assertTrue(KeywordList.userTerms("!!!").isEmpty());
        assertTrue(KeywordList.userTerms(null).isEmpty());
    }

    @Test
    void theSameWordIsNotAddedTwice() {
        long cats = KeywordList.defaultsFor("cat Cat cat").getList().stream()
                .filter(k -> k.getName().equals("cat")).count();
        assertEquals(1, cats);
    }

    @Test
    void movieWordsInOtherLanguagesAreNotUserTerms() {
        assertEquals(List.of("ねこ"), KeywordList.userTerms("ねこ 映画"));
        assertEquals(List.of("고양이"), KeywordList.userTerms("고양이 영화"));
        assertEquals(List.of("кот"), KeywordList.userTerms("кот фильм"));
        assertEquals(List.of("友情"), KeywordList.userTerms("友情 电影"));
    }

    @Test
    void filmPagesScoreHigherInEveryLanguage() throws java.io.IOException {
        // 每一列:查詢、電影相關的網頁、只提到查詢字的網頁
        String[][] cases = {
            {"ねこ", "ねこ 映画 レビュー あらすじ", "ねこ ごはん"},
            {"고양이", "고양이 영화 리뷰 감독 줄거리", "고양이 사료"},
            {"แมว", "แมว หนัง รีวิว ผู้กำกับ เรื่องย่อ", "แมว อาหาร"},
            {"кот", "кот фильма рецензия режиссёр сюжет", "кот корм"},
        };
        for (String[] c : cases) {
            assertTrue(score(c[0], c[1]) > score(c[0], c[2]), c[0] + ": " + c[1] + " vs " + c[2]);
        }
    }

    @Test
    void thaiBookIsNotCountedAsMovie() throws java.io.IOException {
        // หนังสือ(書)裡面有 หนัง(電影),真實搜尋 แมว 時第一名是一篇講貓的書的文章
        assertEquals(score("แมว", "แมว อาหาร"), score("แมว", "แมว หนังสือ ดูหนังสือ"));
        assertTrue(score("แมว", "แมว โรงหนัง ตัวอย่างหนัง") > score("แมว", "แมว อาหาร"));
    }

    private static double score(String query, String content) throws java.io.IOException {
        WebPage page = new WebPage("https://example.com", "t",
                new edu.nccu.moviefinder.service.WordCounter("https://example.com", content));
        page.setScore(KeywordList.defaultsFor(query));
        return page.getScore();
    }
}
