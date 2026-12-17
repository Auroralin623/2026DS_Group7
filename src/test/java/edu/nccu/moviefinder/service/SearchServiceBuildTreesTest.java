package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.nccu.moviefinder.model.WebPage;
import edu.nccu.moviefinder.model.WebTree;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 確認網站樹是同時建立的,而且順序、失敗處理都和一個一個建立時相同。不連網。 */
class SearchServiceBuildTreesTest {

    private SearchService service(SubLinkCrawler crawler) {
        return new SearchService(null, null, crawler, null, null) {
            @Override
            protected WebPage newPage(String url, String title) {
                return new WebPage(url, title, new WordCounter(url, ""));
            }
        };
    }

    private LinkedHashMap<String, String> sites(int count) {
        LinkedHashMap<String, String> results = new LinkedHashMap<>();
        for (int i = 1; i <= count; i++) {
            results.put("https://site" + i + ".example/", "Site " + i);
        }
        return results;
    }

    @Test
    void sitesAreCrawledAtTheSameTime() {
        int count = 4;
        CountDownLatch allStarted = new CountDownLatch(count);
        // 每個網站都等到所有網站開始了才回傳。一個接一個做的話,第一個永遠等不到其他人。
        SubLinkCrawler crawler = new SubLinkCrawler(5) {
            @Override
            public List<String> getSubLinks(String url) throws IOException {
                allStarted.countDown();
                try {
                    if (!allStarted.await(2, TimeUnit.SECONDS)) {
                        throw new IOException("the other sites never started");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                return List.of(url + "sub");
            }
        };

        List<WebTree> trees = service(crawler).buildTrees(sites(count));

        assertEquals(count, trees.size());
        for (WebTree tree : trees) {
            assertEquals(1, tree.getRoot().getChildren().size());
        }
    }

    @Test
    void treesKeepTheOrderOfTheSearchResults() {
        // 排在前面的網站比較慢,確認結果不會變成「誰先做完誰排前面」
        SubLinkCrawler crawler = new SubLinkCrawler(5) {
            @Override
            public List<String> getSubLinks(String url) throws IOException {
                if (url.contains("site1")) {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return List.of();
            }
        };

        List<WebTree> trees = service(crawler).buildTrees(sites(3));

        assertEquals(
                List.of("https://site1.example/", "https://site2.example/", "https://site3.example/"),
                trees.stream().map(t -> t.getRoot().getWebPage().getUrl()).toList());
    }

    @Test
    void aSiteThatFailsIsSkippedAndOneWithoutSubpagesIsKept() {
        SubLinkCrawler crawler = new SubLinkCrawler(5) {
            @Override
            public List<String> getSubLinks(String url) throws IOException {
                if (url.contains("site1")) {
                    throw new IOException("HTTP 500");
                }
                if (url.contains("site2")) {
                    throw new IllegalStateException("unexpected");
                }
                return List.of(url + "sub");
            }
        };

        List<WebTree> trees = service(crawler).buildTrees(sites(3));

        assertEquals(
                List.of("https://site1.example/", "https://site3.example/"),
                trees.stream().map(t -> t.getRoot().getWebPage().getUrl()).toList());
        assertTrue(trees.get(0).getRoot().getChildren().isEmpty());
        assertEquals(1, trees.get(1).getRoot().getChildren().size());
    }

    private WebTree scoredTree(String url, String title, double score) {
        return new WebTree(edu.nccu.moviefinder.model.WebNode.fixture(
                WebPage.fixture(url, title, new java.util.HashMap<>(), score), score));
    }

    @Test
    void theSameTitleOnTheSameSiteIsListedOnce() {
        // 同一篇文章的兩個網址(例如 WordPress 的 ?p= 短網址和正式網址)
        List<WebTree> trees = List.of(
                scoredTree("https://animallot.com?p=25647", "Animals A Movie - Animallot", 644),
                scoredTree("https://www.animallot.com/animals-a-movie", "animals a movie - animallot ", 608),
                scoredTree("https://tme.net?p=32409", "17+ Best Movies About Animals", 470));

        List<WebTree> kept = service(new SubLinkCrawler(5)).dropRepeatedTitlesOnSameSite(trees);

        assertEquals(
                List.of("https://animallot.com?p=25647", "https://tme.net?p=32409"),
                kept.stream().map(t -> t.getRoot().getWebPage().getUrl()).toList());
    }

    @Test
    void simplifiedAndTraditionalCopiesOfOneArticleAreListedOnce() {
        // 真實搜尋「郁方」:同一篇維基百科條目的簡體版和繁體版,只差在網站名稱的寫法
        List<WebTree> trees = List.of(
                scoredTree("https://zh.wikipedia.org/wiki/%E9%83%81%E6%96%B9?oldformat=t",
                        "郁芳 - 维基百科，自由的百科全书", 214),
                scoredTree("https://zh.wikipedia.org/zh-hant/%E9%83%81%E8%8A%B3",
                        "郁芳 - 維基百科，自由的百科全書", 209),
                scoredTree("https://looryfilm.tw/tag/x", "郁方 彙整 - 如履的電影筆記", 150),
                scoredTree("https://looryfilm.tw/?p=1", "【影評】郁方主演的電影 | 如履的電影筆記", 140));

        List<WebTree> kept = service(new SubLinkCrawler(5)).dropRepeatedTitlesOnSameSite(trees);

        assertEquals(
                List.of("https://zh.wikipedia.org/wiki/%E9%83%81%E6%96%B9?oldformat=t",
                        "https://looryfilm.tw/tag/x", "https://looryfilm.tw/?p=1"),
                kept.stream().map(t -> t.getRoot().getWebPage().getUrl()).toList());
    }

    @Test
    void differentArticlesOrDifferentSitesAreAllKept() {
        List<WebTree> trees = List.of(
                scoredTree("https://en.wikipedia.org/wiki/The_Animals_Film", "The Animals Film - Wikipedia", 500),
                scoredTree("https://en.wikipedia.org/wiki/List_of_films_about_animals", "List of films about animals - Wikipedia", 300),
                scoredTree("https://a.example/x", "Best Animal Movies", 200),
                scoredTree("https://b.example/y", "Best Animal Movies", 100),
                // 沒有標題時標題欄放的是網址,無從判斷是不是同一篇
                scoredTree("https://c.example/1", "https://c.example/1", 50));

        assertEquals(5, service(new SubLinkCrawler(5)).dropRepeatedTitlesOnSameSite(trees).size());
    }

    @Test
    void titlesThatNameAnotherKindOfWorkAreRecognised() {
        assertTrue(SearchService.isAnotherKindOfWork("友情(日本舞台劇)_中文百科全書"));
        assertTrue(SearchService.isAnotherKindOfWork("友情(任德耀執導兒童劇):主要演員,劇情,榮譽,_中文百科全書"));
        assertTrue(SearchService.isAnotherKindOfWork("友情（詹雅雯演唱歌曲）"));
        assertTrue(SearchService.isAnotherKindOfWork("Animals (Pink Floyd album) - Wikipedia"));
        assertTrue(SearchService.isAnotherKindOfWork("Cats (musical) - Wikipedia"));
        assertTrue(SearchService.isAnotherKindOfWork("The Lion King (video game)"));
    }

    @Test
    void filmsAndOrdinaryTitlesAreKept() {
        assertEquals(false, SearchService.isAnotherKindOfWork("Friendship (2024 film) - Wikipedia"));
        assertEquals(false, SearchService.isAnotherKindOfWork("Cats (2019 film) - Wikipedia"));
        assertEquals(false, SearchService.isAnotherKindOfWork("Mamma Mia! (musical film)"));
        assertEquals(false, SearchService.isAnotherKindOfWork("真摯的友情:劇情簡介,主要演員,_中文百科全書"));
        assertEquals(false, SearchService.isAnotherKindOfWork("Playing With Fire (2019) | Rotten Tomatoes"));
        assertEquals(false, SearchService.isAnotherKindOfWork("10 Best Movies Based on a Novel"));
        assertEquals(false, SearchService.isAnotherKindOfWork("Best Dog Movies (Display Edition)"));
        assertEquals(false, SearchService.isAnotherKindOfWork(null));
    }

    @Test
    void otherKindsOfWorkAreLeftOutOfTheResults() {
        List<WebTree> trees = List.of(
                scoredTree("https://a.example/1", "友情(日本舞台劇)_中文百科全書", 360),
                scoredTree("https://a.example/2", "真摯的友情:劇情簡介,主要演員,_中文百科全書", 207));

        List<WebTree> kept = service(new SubLinkCrawler(5)).dropOtherKindsOfWork(trees);

        assertEquals(List.of("https://a.example/2"), kept.stream().map(t -> t.getRoot().getWebPage().getUrl()).toList());
    }

    @Test
    void theSameArticleOnAnotherSubdomainIsListedOnce() {
        // 繁體版和簡體版:標題用字不同,但主網域和路徑相同
        List<WebTree> trees = List.of(
                scoredTree("https://tc.tgcchinese.org/article/11-movies-male-friendship", "11 部關於男性友誼的電影", 84),
                scoredTree("https://www.tgcchinese.org/article/11-movies-male-friendship/", "11 部关于男性友谊的电影", 80),
                scoredTree("https://womany.net/read/article/3003", "比電影劇情更真實寶貴的友情", 66));

        List<WebTree> kept = service(new SubLinkCrawler(5)).dropSameArticleOnSiblingSites(trees);

        assertEquals(
                List.of("https://tc.tgcchinese.org/article/11-movies-male-friendship", "https://womany.net/read/article/3003"),
                kept.stream().map(t -> t.getRoot().getWebPage().getUrl()).toList());
    }

    @Test
    void wikipediaCopiesInBothScriptsWithDifferentTitlesAreListedOnce() {
        // 真實搜尋「cat 貓 ねこ」:《貓的報恩》的繁體版和簡體版連標題的字都不同,
        // 但兩頁的 canonical 網址指向同一篇條目
        String traditional = "https://zh.wikipedia.org/zh-tw/%E8%B2%93%E7%9A%84%E5%A0%B1%E6%81%A9";
        String simplified = "https://zh.wikipedia.org/zh-cn/%E7%8C%AB%E7%9A%84%E6%8A%A5%E6%81%A9";
        SearchService service = new SearchService(null, null, new SubLinkCrawler(5), null, null) {
            @Override
            protected String canonicalUrlOf(String url) {
                // 和真實網頁一樣:繁體頁指向 /wiki/,簡體頁指向自己
                return url.equals(traditional)
                        ? "https://zh.wikipedia.org/wiki/%E7%8C%AB%E7%9A%84%E6%8A%A5%E6%81%A9"
                        : url;
            }
        };
        List<WebTree> trees = List.of(
                scoredTree(traditional, "貓的報恩 - 維基百科，自由的百科全書", 300),
                scoredTree(simplified, "猫的报恩 - 维基百科，自由的百科全书", 290),
                scoredTree("https://zh.wikipedia.org/zh-tw/%E8%B2%93", "貓 - 維基百科，自由的百科全書", 100));

        List<WebTree> kept = service.dropSameArticleOnSiblingSites(trees);

        assertEquals(List.of(traditional, "https://zh.wikipedia.org/zh-tw/%E8%B2%93"),
                kept.stream().map(t -> t.getRoot().getWebPage().getUrl()).toList());
    }

    @Test
    void encodedAndUnencodedAddressesOfOneArticleMatch() {
        assertEquals(SearchService.articleKey("https://zh.wikipedia.org/wiki/%E7%8C%AB%E7%9A%84%E6%8A%A5%E6%81%A9"),
                SearchService.articleKey("https://zh.wikipedia.org/wiki/猫的报恩"));
        assertEquals(SearchService.articleKey("https://zh.wikipedia.org/wiki/%E7%8C%AB%E7%9A%84%E6%8A%A5%E6%81%A9"),
                SearchService.articleKey("https://zh.m.wikipedia.org/zh-hans/%E7%8C%AB%E7%9A%84%E6%8A%A5%E6%81%A9"));
        // 維基百科的每個路徑都是一篇條目,一個字的條目「貓」也要比對
        assertEquals("wikipedia.org/wiki/猫", SearchService.articleKey("https://zh.wikipedia.org/zh-cn/%E7%8C%AB"));
    }

    @Test
    void differentArticlesAndShortSharedPathsAreKept() {
        List<WebTree> trees = List.of(
                // 同一個部落格平台上兩個人的文章
                scoredTree("https://amesily1936.pixnet.net/blog/posts/8230466723", "A", 150),
                scoredTree("https://lindordiary.pixnet.net/blog/posts/16036555430", "B", 140),
                // 每個子網域都有的短路徑
                scoredTree("https://a.example.com/blog", "C", 130),
                scoredTree("https://b.example.com/blog", "D", 120),
                // 不同網站剛好路徑相同
                scoredTree("https://one.example/movies-about-friendship", "E", 110),
                scoredTree("https://two.example/movies-about-friendship", "F", 100));

        assertEquals(6, service(new SubLinkCrawler(5)).dropSameArticleOnSiblingSites(trees).size());
    }

    @Test
    void mainDomainKeepsCountryCategories() {
        assertEquals("wikipedia.org", SearchService.mainDomain("en.wikipedia.org"));
        assertEquals("example.com.tw", SearchService.mainDomain("news.example.com.tw"));
        assertEquals("newton.com.tw", SearchService.mainDomain("newton.com.tw"));
        assertEquals("bbc.co.uk", SearchService.mainDomain("www.bbc.co.uk"));
    }

    @Test
    void noResultsMeansNoTrees() {
        assertTrue(service(new SubLinkCrawler(5)).buildTrees(new LinkedHashMap<>()).isEmpty());
    }

    @Test
    void searchAndTagPagesAreRecognisedFromThePathOrQuery() {
        assertTrue(SearchService.isListingPage("https://www.ctwant.com/search/%E6%94%9D/"));
        assertTrue(SearchService.isListingPage("https://vocus.cc/tags/%E6%9E%97"));
        assertTrue(SearchService.isListingPage("https://blog.example/tag/cat+movie"));
        assertTrue(SearchService.isListingPage("https://news.example/list?q=cat"));
        assertFalse(SearchService.isListingPage("https://health.tvbs.com.tw/cancer/361035"));
        // 網域名稱或文章網址裡剛好有這些字不算
        assertFalse(SearchService.isListingPage("https://search.example/article/1"));
        assertFalse(SearchService.isListingPage("https://blog.example/tagged-cats-movie-review"));
    }

    @Test
    void nonFilmListingPagesAreNotExpanded() {
        SubLinkCrawler crawler = new SubLinkCrawler(5) {
            @Override
            public List<String> getSubLinks(String url) {
                return List.of("https://site.example/article/1");
            }
        };
        SearchService service = service(crawler);

        // 新聞網站的搜尋頁:只留主頁
        assertEquals(0, service.buildTree("https://www.ctwant.com/search/x", "「攝護腺癌」相關新聞 | CTWANT")
                .getRoot().getChildren().size());
        // 電影網站的標籤頁:標題有 movies,照常展開
        assertEquals(1, service.buildTree("https://bestsimilar.com/tag/692-cooking", "Cooking movies | Best and New films")
                .getRoot().getChildren().size());
        // 一般文章照常展開
        assertEquals(1, service.buildTree("https://health.example/cancer/1", "攝護腺癌治療")
                .getRoot().getChildren().size());
    }

    @Test
    void listingPagesAreNotAddedAsSubpages() {
        SubLinkCrawler crawler = new SubLinkCrawler(5) {
            @Override
            public List<String> getSubLinks(String url) {
                return List.of("https://tw.news.yahoo.com/tag/%E6%94%9D", "https://tw.news.yahoo.com/news-story/");
            }
        };
        WebTree tree = service(crawler).buildTree("https://tw.news.yahoo.com/psa-1.html", "PSA指數揪攝護腺癌");

        assertEquals(1, tree.getRoot().getChildren().size());
        assertEquals("https://tw.news.yahoo.com/news-story/", tree.getRoot().getChildren().get(0).getWebPage().getUrl());
    }
}
