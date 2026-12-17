package edu.nccu.moviefinder.service;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 找出 Top match 那部電影的海報和觀看連結,給結果頁的 Top match 卡片使用。
 *
 * 1. 從 Top match 的標題取出片名:有《片名》時用書名號裡的字,否則用搜尋字詞。
 * 2. 用 TMDB 搜尋片名,取得海報;再查台灣有哪些平台可以看(資料來自 JustWatch)。
 * 3. TMDB 查不到或沒有設定 TMDB_API_KEY 時,改用網頁自己的分享圖片(og:image),觀看連結改成 YouTube 搜尋。
 *
 * TMDB 非商業用途免費,要在 About 頁註明資料來源。同一部片的結果會記住,不重複查詢。
 */
@Service
public class FilmFinder {

    private static final Logger log = LoggerFactory.getLogger(FilmFinder.class);

    static final String API = "https://api.themoviedb.org/3";
    static final String POSTER_BASE = "https://image.tmdb.org/t/p/w342";
    static final String COUNTRY = "TW";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Pattern BOOK_TITLE = Pattern.compile("《([^《》]{1,40})》");
    private static final Set<String> GENERIC_WORDS = Set.of("movie", "movies", "film", "films", "電影", "电影");

    /** 卡片要顯示的電影資料。posterUrl 可能是 null(沒有圖片時用原本的電影圖示)。 */
    public record Film(String name, String year, String posterUrl, String watchUrl,
                       List<String> providers, boolean fromTmdb) {

        /** 觀看連結是 TMDB 的「在哪裡看」頁面(有平台資料)。否則是 YouTube 搜尋。 */
        public boolean hasProviders() {
            return !providers.isEmpty();
        }
    }

    private final String apiKey;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Map<String, Optional<TmdbMovie>> cache = new ConcurrentHashMap<>();
    /** 片名 + 網址 → 卡片資料。重新整理結果頁時不必重新查詢、重新抓圖片。 */
    private final Map<String, Film> films = new ConcurrentHashMap<>();

    public FilmFinder(@Value("${tmdb.api-key:}") String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public boolean hasTmdbKey() {
        return !apiKey.isEmpty();
    }

    /** Top match 卡片的電影資料。任何一步失敗都不會丟例外,最差的情況是只有 YouTube 連結、沒有圖片。 */
    public Film find(String query, String pageTitle, String pageUrl) {
        String name = filmName(query, pageTitle);
        return films.computeIfAbsent(key(name) + "\n" + pageUrl, k -> build(name, pageUrl));
    }

    private Film build(String name, String pageUrl) {
        Optional<TmdbMovie> movie = hasTmdbKey() ? cache.computeIfAbsent(key(name), k -> lookup(name)) : Optional.empty();
        if (movie.isPresent()) {
            TmdbMovie m = movie.get();
            String poster = m.posterPath() == null ? pageImage(pageUrl) : POSTER_BASE + m.posterPath();
            String watch = m.watchUrl() == null ? youtubeSearch(m.title()) : m.watchUrl();
            return new Film(m.title(), m.year(), poster, watch, m.providers(), true);
        }
        return new Film(name, "", pageImage(pageUrl), youtubeSearch(name), List.of(), false);
    }

    /**
     * 片名:標題裡有《片名》就用它(例如「攝護腺癌…紀錄片《慢慢來》入選電影節」→「慢慢來」),
     * 否則用搜尋字詞去掉 movie、電影這類通用字(Top match 只在前幾名的標題都以搜尋字詞開頭時出現)。
     */
    static String filmName(String query, String pageTitle) {
        if (pageTitle != null) {
            Matcher m = BOOK_TITLE.matcher(pageTitle);
            if (m.find()) {
                return m.group(1).trim();
            }
        }
        List<String> words = new ArrayList<>();
        for (String word : query.trim().split("\\s+")) {
            if (!word.isEmpty() && !GENERIC_WORDS.contains(word.toLowerCase(Locale.ROOT))) {
                words.add(word);
            }
        }
        return words.isEmpty() ? query.trim() : String.join(" ", words);
    }

    static String youtubeSearch(String name) {
        return "https://www.youtube.com/results?search_query=" + URLEncoder.encode(name, StandardCharsets.UTF_8);
    }

    /** 比對片名用:只留文字和數字,所以「鬼滅之刃：無限城篇」和「劇場版「鬼滅之刃」無限城篇」可以對上。 */
    static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }

    record TmdbMovie(int id, String title, String year, String posterPath, String watchUrl, List<String> providers) {
    }

    private Optional<TmdbMovie> lookup(String name) {
        try {
            String search = get("/search/movie?include_adult=false&language=zh-TW&query="
                    + URLEncoder.encode(name, StandardCharsets.UTF_8));
            Optional<TmdbMovie> found = pickMovie(search, name);
            if (found.isEmpty()) {
                return found;
            }
            TmdbMovie m = found.get();
            try {
                return Optional.of(withProviders(m, get("/movie/" + m.id() + "/watch/providers")));
            } catch (IOException e) {
                // 平台資料查不到時,仍然用 TMDB 的海報和片名
                log.warn("TMDB watch providers failed for \"{}\": {}", name, e.getMessage());
                return found;
            }
        } catch (IOException e) {
            log.warn("TMDB lookup failed for \"{}\": {}", name, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 搜尋結果中片名相符的電影。TMDB 也會回傳片名只有部分相同的電影(搜尋「慢慢來」會出現「慢慢來吧」),
     * 所以先找片名(中文或原文)完全相同的;沒有的話,才接受片名包含搜尋字詞的第一部。
     */
    Optional<TmdbMovie> pickMovie(String json, String name) throws IOException {
        String wanted = key(name);
        JsonNode results = read(json).path("results");
        for (boolean exact : new boolean[] {true, false}) {
            for (JsonNode item : results) {
                if (titleMatches(item, wanted, exact)) {
                    return Optional.of(movieOf(item));
                }
            }
        }
        return Optional.empty();
    }

    private static boolean titleMatches(JsonNode item, String wanted, boolean exact) {
        for (String field : List.of("title", "original_title")) {
            String title = key(item.path(field).asString(""));
            if (!title.isEmpty() && (exact ? title.equals(wanted) : wanted.length() >= 2 && title.contains(wanted))) {
                return true;
            }
        }
        return false;
    }

    private static TmdbMovie movieOf(JsonNode item) {
        String title = item.path("title").asString("");
        String original = item.path("original_title").asString("");
        String date = item.path("release_date").asString("");
        String poster = item.path("poster_path").isString() ? item.path("poster_path").asString() : null;
        return new TmdbMovie(item.path("id").asInt(), title.isEmpty() ? original : title,
                date.length() >= 4 ? date.substring(0, 4) : "", poster, null, List.of());
    }

    /** 台灣的觀看平台(訂閱、租借、購買、免費),和 TMDB 的「在哪裡看」頁面。台灣沒有資料時不給連結。 */
    TmdbMovie withProviders(TmdbMovie m, String json) throws IOException {
        JsonNode country = read(json).path("results").path(COUNTRY);
        if (country.isMissingNode() || !country.path("link").isString()) {
            return m;
        }
        Set<String> names = new LinkedHashSet<>();
        for (String type : List.of("flatrate", "free", "ads", "rent", "buy")) {
            for (JsonNode p : country.path(type)) {
                String providerName = p.path("provider_name").asString("");
                if (!providerName.isEmpty()) {
                    names.add(providerName);
                }
            }
        }
        if (names.isEmpty()) {
            return m;
        }
        return new TmdbMovie(m.id(), m.title(), m.year(), m.posterPath(), country.path("link").asString(),
                List.copyOf(names));
    }

    private JsonNode read(String json) throws IOException {
        try {
            return mapper.readTree(json);
        } catch (JacksonException e) {
            throw new IOException("TMDB returned invalid JSON", e);
        }
    }

    /**
     * 送出 TMDB 請求。設定頁的「API Read Access Token」(很長、以 eyJ 開頭)放在 Authorization 標頭,
     * 「API Key」(32 個字元)放在 api_key 參數;兩種都能用。測試時覆寫,就不必連網。
     */
    protected String get(String pathAndQuery) throws IOException {
        boolean token = apiKey.startsWith("eyJ");
        String url = API + pathAndQuery + (token ? "" : (pathAndQuery.contains("?") ? "&" : "?") + "api_key=" + apiKey);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT)
                .header("Accept", "application/json");
        if (token) {
            request.header("Authorization", "Bearer " + apiKey);
        }
        HttpResponse<String> response;
        try {
            response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("TMDB request was interrupted", e);
        }
        if (response.statusCode() != 200) {
            throw new IOException(response.statusCode() == 401
                    ? "TMDB rejected the API key (HTTP 401). Check TMDB_API_KEY."
                    : "TMDB request failed (HTTP " + response.statusCode() + ").");
        }
        return response.body();
    }

    /** 網頁自己的分享圖片(og:image 或 twitter:image),沒有或讀不到時回傳 null。 */
    protected String pageImage(String pageUrl) {
        if (pageUrl == null || pageUrl.isBlank()) {
            return null;
        }
        try {
            Document doc = Jsoup.connect(pageUrl).userAgent("Mozilla/5.0").timeout((int) TIMEOUT.toMillis()).get();
            return imageOf(doc);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    static String imageOf(Document doc) {
        for (String selector : List.of("meta[property=og:image]", "meta[name=og:image]", "meta[name=twitter:image]")) {
            String url = doc.select(selector).attr("abs:content");
            if (url.startsWith("https://") || url.startsWith("http://")) {
                return url;
            }
        }
        return null;
    }
}
