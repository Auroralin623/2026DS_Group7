package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

class FilmFinderTest {

    private static final String SEARCH = """
            {"results":[
              {"id":1,"title":"慢慢來吧","original_title":"Take It Slow","release_date":"2010-01-01","poster_path":"/other.jpg"},
              {"id":42,"title":"慢慢來","original_title":"Slow Down","release_date":"2025-05-01","poster_path":"/poster.jpg"}]}
            """;
    private static final String PROVIDERS = """
            {"id":42,"results":{
              "US":{"link":"https://www.themoviedb.org/movie/42/watch?locale=US","flatrate":[{"provider_name":"Hulu"}]},
              "TW":{"link":"https://www.themoviedb.org/movie/42/watch?locale=TW",
                    "flatrate":[{"provider_name":"Netflix"}],"rent":[{"provider_name":"Apple TV"},{"provider_name":"Netflix"}]}}}
            """;

    /** 回傳固定 JSON 的 FilmFinder,並記下送出的請求。 */
    private static class Fake extends FilmFinder {
        final Map<String, String> replies;
        final List<String> requests = new ArrayList<>();
        int pageImageCalls;

        Fake(String key, Map<String, String> replies) {
            super(key);
            this.replies = replies;
        }

        @Override
        protected String get(String pathAndQuery) throws IOException {
            requests.add(pathAndQuery);
            for (Map.Entry<String, String> e : replies.entrySet()) {
                if (pathAndQuery.startsWith(e.getKey())) {
                    return e.getValue();
                }
            }
            throw new IOException("TMDB request failed (HTTP 404).");
        }

        @Override
        protected String pageImage(String pageUrl) {
            pageImageCalls++;
            return "https://site.example/og.jpg";
        }
    }

    @Test
    void filmNameComesFromBookTitleMarksOrTheQuery() {
        assertEquals("慢慢來", FilmFinder.filmName("攝護腺癌", "攝護腺癌零容許組織紀錄片《慢慢來》入選CineHealth電影節"));
        assertEquals("Inception", FilmFinder.filmName("Inception movie", "Inception (2010) - IMDb"));
        assertEquals("水餃皇后", FilmFinder.filmName("水餃皇后 電影", "水餃皇后 - 維基百科"));
        assertEquals("movie", FilmFinder.filmName("movie", null));
    }

    @Test
    void tmdbPosterAndTaiwanProvidersAreUsed() {
        Fake finder = new Fake("abc", Map.of("/search/movie", SEARCH, "/movie/42/watch/providers", PROVIDERS));

        FilmFinder.Film film = finder.find("攝護腺癌", "紀錄片《慢慢來》入選電影節", "https://news.example/1");

        assertTrue(film.fromTmdb());
        assertEquals("慢慢來", film.name());
        assertEquals("2025", film.year());
        assertEquals("https://image.tmdb.org/t/p/w342/poster.jpg", film.posterUrl());
        assertEquals("https://www.themoviedb.org/movie/42/watch?locale=TW", film.watchUrl());
        assertEquals(List.of("Netflix", "Apple TV"), film.providers());
        assertTrue(finder.requests.get(0).contains("language=zh-TW"));
        assertEquals(0, finder.pageImageCalls);
    }

    @Test
    void onlyAnExactOrContainingTitleCounts() throws IOException {
        FilmFinder finder = new FilmFinder("k");
        assertEquals(42, finder.pickMovie(SEARCH, "慢慢來").orElseThrow().id());
        assertEquals(1, finder.pickMovie(SEARCH, "take it slow").orElseThrow().id());
        assertTrue(finder.pickMovie(SEARCH, "水餃皇后").isEmpty());
    }

    @Test
    void punctuationAndSpacesAreIgnoredWhenMatchingTitles() throws IOException {
        String search = """
                {"results":[{"id":7,"title":"劇場版「鬼滅之刃」無限城篇 第一章 猗窩座再襲",
                             "original_title":"劇場版「鬼滅の刃」無限城編 第一章 猗窩座再来","release_date":"2025-07-18"}]}
                """;
        FilmFinder finder = new FilmFinder("k");
        assertEquals(7, finder.pickMovie(search, "鬼滅之刃：無限城篇").orElseThrow().id());
        assertEquals(7, finder.pickMovie(search, "鬼滅之刃 無限城篇").orElseThrow().id());
        assertEquals("鬼滅之刃無限城篇", FilmFinder.key("「鬼滅之刃」：無限城篇 "));
    }

    @Test
    void withoutTaiwanProvidersTheCardLinksToYouTube() {
        Fake finder = new Fake("abc", Map.of("/search/movie", SEARCH,
                "/movie/42/watch/providers", "{\"id\":42,\"results\":{\"US\":{\"link\":\"https://x\"}}}"));

        FilmFinder.Film film = finder.find("慢慢來", "慢慢來", "https://news.example/1");

        assertTrue(film.fromTmdb());
        assertFalse(film.hasProviders());
        assertEquals("https://www.youtube.com/results?search_query=%E6%85%A2%E6%85%A2%E4%BE%86", film.watchUrl());
    }

    @Test
    void notFoundOnTmdbFallsBackToThePageImageAndYouTube() {
        Fake finder = new Fake("abc", Map.of("/search/movie", "{\"results\":[]}"));

        FilmFinder.Film film = finder.find("水餃皇后", "水餃皇后影評", "https://news.example/2");

        assertFalse(film.fromTmdb());
        assertEquals("水餃皇后", film.name());
        assertEquals("https://site.example/og.jpg", film.posterUrl());
        assertTrue(film.watchUrl().startsWith("https://www.youtube.com/results?search_query="));
    }

    @Test
    void withoutAKeyTmdbIsNotCalled() {
        Fake finder = new Fake("", Map.of());

        FilmFinder.Film film = finder.find("Inception", "Inception - Wikipedia", "https://en.wikipedia.org/wiki/Inception");

        assertFalse(finder.hasTmdbKey());
        assertTrue(finder.requests.isEmpty());
        assertFalse(film.fromTmdb());
    }

    @Test
    void tmdbErrorsAndRepeatSearchesDoNotBreakTheCard() {
        Fake finder = new Fake("abc", Map.of());

        FilmFinder.Film first = finder.find("Inception", "Inception", "https://a.example");
        FilmFinder.Film again = finder.find("Inception", "Inception", "https://a.example");

        assertFalse(first.fromTmdb());
        assertEquals(first, again);
        assertEquals(1, finder.requests.size());
        assertEquals(1, finder.pageImageCalls);
    }

    @Test
    void pageImageIsReadFromOpenGraphOrTwitterTags() {
        String base = "https://site.example/film/1";
        assertEquals("https://site.example/img/p.jpg", FilmFinder.imageOf(Jsoup.parse(
                "<head><meta property='og:image' content='/img/p.jpg'></head>", base)));
        assertEquals("https://cdn.example/t.png", FilmFinder.imageOf(Jsoup.parse(
                "<head><meta name='twitter:image' content='https://cdn.example/t.png'></head>", base)));
        assertNull(FilmFinder.imageOf(Jsoup.parse("<head><meta property='og:image' content='data:image/png;base64,xx'></head>", base)));
        assertNull(FilmFinder.imageOf(Jsoup.parse("<head></head>", base)));
    }
}
