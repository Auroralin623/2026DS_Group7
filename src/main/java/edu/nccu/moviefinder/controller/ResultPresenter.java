package edu.nccu.moviefinder.controller;

import edu.nccu.moviefinder.model.SearchResult;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 把搜尋結果整理成頁面要顯示的資料。只用網址和標題判斷,不需要額外的 API。
 */
public final class ResultPresenter {

    /** 判斷「搜尋某一部電影」時檢查的結果數。 */
    static final int TOP_N = 5;
    /** 前 TOP_N 筆中,至少這麼多筆標題以搜尋字詞開頭,就顯示 Top match。 */
    static final int NARROW_MIN_MATCHES = 2;
    /** 第一名不是那部片時,前 TOP_N 筆至少要這麼多筆是,才把第一筆符合的放大成 Top match。 */
    static final int NARROW_MIN_MATCHES_WITHOUT_FIRST = 3;
    /** 搜尋字詞後面接這些字的標題是片單,不是那部片,例如「Friendship movies | Best and New films」。 */
    private static final java.util.regex.Pattern LIST_AFTER_QUERY = java.util.regex.Pattern.compile(
            "^[\\s:：-]*(movies|films|電影推薦|電影清單|相關電影|片單)");
    /** 英文影評標題開頭的「Review:」「Movie review -」,只認小寫(startsWithFilm 已先轉小寫)。 */
    private static final java.util.regex.Pattern REVIEW_PREFIX = java.util.regex.Pattern.compile(
            "^\\s*(?:(?:movie|film)\\s+)?reviews?\\s*[:：|\\-–—]\\s*");
    static final int MAX_SOURCES = 6;
    /** 一開始顯示的結果筆數,其餘按「顯示全部」才展開。和 style.css 的 .is-collapsed 規則一致。 */
    public static final int VISIBLE_RESULTS = 10;
    /** 分數顯示到小數一位,絕對值小於這個數字會顯示成 0.0 或 -0.0,所以不列出。 */
    private static final double SHOWN_MIN = 0.05;

    private static final Set<String> GENERIC_WORDS = Set.of("movie", "movies", "film", "films");

    /** 網域 → 顯示名稱。順序不重要,子網域也算(例如 en.wikipedia.org)。 */
    private static final Map<String, String> SOURCES = new LinkedHashMap<>();

    static {
        SOURCES.put("wikipedia.org", "Wikipedia");
        SOURCES.put("imdb.com", "IMDb");
        SOURCES.put("rottentomatoes.com", "Rotten Tomatoes");
        SOURCES.put("metacritic.com", "Metacritic");
        SOURCES.put("letterboxd.com", "Letterboxd");
        SOURCES.put("themoviedb.org", "TMDB");
        SOURCES.put("reddit.com", "Reddit");
        SOURCES.put("youtube.com", "YouTube");
        SOURCES.put("netflix.com", "Netflix");
        SOURCES.put("disney.com", "Disney");
        SOURCES.put("commonsensemedia.org", "Common Sense Media");
    }

    public record Source(String label, String url) {
    }

    public record Contribution(String keyword, double value, int percent) {
    }

    private ResultPresenter() {
    }

    /** 網址的主機名稱,去掉 www.,無法解析時回傳空字串。 */
    public static String host(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** 知名電影相關網站的名稱,不認得時回傳 null。 */
    public static String sourceLabel(String url) {
        String host = host(url);
        for (Map.Entry<String, String> source : SOURCES.entrySet()) {
            if (host.equals(source.getKey()) || host.endsWith("." + source.getKey())) {
                return source.getValue();
            }
        }
        return null;
    }

    /** 搜尋字串的長度上限(字數,emoji 算一個字)。搜尋引擎對太長的查詢會回錯誤,畫面會變成「搜尋暫時無法使用」。 */
    public static final int MAX_QUERY_LENGTH = 100;

    /**
     * 整理使用者輸入的字串:
     * - NFKC 正規化,全形 ｃａｔ 和 cat、分開打的 e + ́ 和 é 視為相同;
     * - 刪掉看不見的格式字元(零寬空白 U+200B、BOM),否則 c​at 看起來是 cat 卻什麼都比對不到;
     * - 控制字元換成空白、去掉頭尾空白、把連續空白合成一個;
     * - 超過長度上限就截斷,但不會把 emoji 這類兩個 char 的字切成一半。
     */
    public static String cleanQuery(String q) {
        if (q == null) {
            return "";
        }
        String cleaned = edu.nccu.moviefinder.service.TextScripts.normalize(q)
                .replaceAll("\\p{Cf}", "")
                .replaceAll("\\p{Cntrl}", " ")
                .trim()
                .replaceAll("\\s+", " ");
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_QUERY_LENGTH) {
            cleaned = cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_QUERY_LENGTH)).trim();
        }
        return cleaned;
    }

    /** 去掉 movie、film 這類通用字後的搜尋字詞,例如 "dog movie" → "dog"。 */
    static String coreQuery(String q) {
        List<String> words = new ArrayList<>();
        for (String word : q.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (!word.isEmpty() && !GENERIC_WORDS.contains(word)) {
                words.add(word);
            }
        }
        return words.isEmpty() ? q.trim().toLowerCase(Locale.ROOT) : String.join(" ", words);
    }

    /** 前 TOP_N 筆中,標題以搜尋字詞開頭的筆數。 */
    public static int titleMatches(String q, List<SearchResult> results) {
        String core = coreQuery(q);
        if (core.isEmpty()) {
            return 0;
        }
        int matches = 0;
        for (SearchResult r : results.subList(0, Math.min(TOP_N, results.size()))) {
            if (r.getTitle() != null && startsWithFilm(r.getTitle(), core)) {
                matches++;
            }
        }
        return matches;
    }

    /**
     * 標題開頭是不是這部片。開頭的書名號、引號會略過(「《水餃皇后》影評」),
     * 開頭的分類標籤也會略過(「【影評】《鬼滅之刃》」),但片名本身放在【】裡也算(「【鬼滅之刃】無限城篇」)。
     */
    static boolean startsWithFilm(String title, String core) {
        String lower = title.toLowerCase(Locale.ROOT);
        for (String t : List.of(withoutOpeningMarks(lower), withoutOpeningMarks(withoutLeadingTags(lower)),
                withoutOpeningMarks(withoutReviewPrefix(lower)))) {
            if (t.startsWith(core) && !LIST_AFTER_QUERY.matcher(t.substring(core.length())).find()) {
                return true;
            }
        }
        return false;
    }

    /** 去掉標題開頭的書名號、引號和括號,例如「《水餃皇后》影評」→「水餃皇后》影評」。 */
    static String withoutOpeningMarks(String title) {
        return title.replaceFirst("^[\\s《〈「『【〔(（\\[\"“'‘]+", "");
    }

    /**
     * 去掉英文影評標題開頭的「Review:」「Movie review -」「Film Review:」,
     * 例如「REVIEW: "Inception" (2010)」→「"Inception" (2010)」。後面一定要有冒號或破折號,
     * 「Review of the year」這種不會被去掉。
     */
    static String withoutReviewPrefix(String title) {
        return REVIEW_PREFIX.matcher(title).replaceFirst("");
    }

    /** 去掉標題開頭的分類標籤,例如「【影評】【雷】《鬼滅之刃》」→「《鬼滅之刃》」。 */
    static String withoutLeadingTags(String title) {
        return title.replaceFirst("^(\\s*[【\\[〔][^】\\]〕]{1,12}[】\\]〕])+\\s*", "");
    }

    /** 是否像在搜尋某一部電影(而不是廣泛的主題)。是的話,featuredIndex 那一筆會放大成 Top match。 */
    public static boolean isNarrow(String q, List<SearchResult> results) {
        return featuredIndex(q, results) >= 0;
    }

    /**
     * 要放大成 Top match 的結果位置,不是在搜尋某一部電影時回傳 -1。
     * 第一名是那部片時,前 5 筆有 2 筆就夠。第一名不是時(例如「香港電影評論學會」),要有 3 筆,
     * 才不會把「List of films about animals」後面剛好同名的一部片當成使用者要找的電影。
     */
    public static int featuredIndex(String q, List<SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return -1;
        }
        int matches = titleMatches(q, results);
        if (titleMatches(q, results.subList(0, 1)) == 1) {
            return matches >= NARROW_MIN_MATCHES ? 0 : -1;
        }
        if (matches < NARROW_MIN_MATCHES_WITHOUT_FIRST) {
            return -1;
        }
        for (int i = 1; i < Math.min(TOP_N, results.size()); i++) {
            if (titleMatches(q, results.subList(i, i + 1)) == 1) {
                return i;
            }
        }
        return -1;
    }

    /** 第一名以外、來自知名電影網站的結果,每個網站只列一次。 */
    public static List<Source> relatedSources(List<SearchResult> results) {
        List<Source> sources = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SearchResult r : results.subList(Math.min(1, results.size()), results.size())) {
            String label = sourceLabel(r.getUrl());
            if (label != null && seen.add(label)) {
                sources.add(new Source(label, r.getUrl()));
                if (sources.size() == MAX_SOURCES) {
                    break;
                }
            }
        }
        return sources;
    }

    /**
     * 各關鍵字的分數貢獻,由高到低排序,percent 是相對於最大貢獻的比例(畫長條圖用)。
     * 沒有貢獻(顯示出來會是 0.0)的關鍵字不列出。
     */
    public static List<Contribution> contributions(SearchResult r) {
        if (r == null || r.getBreakdown() == null || r.getBreakdown().isEmpty()) {
            return List.of();
        }
        double max = r.getBreakdown().values().stream().mapToDouble(Math::abs).max().orElse(0);
        List<Contribution> list = new ArrayList<>();
        for (Map.Entry<String, Double> e : r.getBreakdown().entrySet()) {
            if (Math.abs(e.getValue()) < SHOWN_MIN) {
                continue;
            }
            int percent = max == 0 ? 0 : (int) Math.round(Math.abs(e.getValue()) / max * 100);
            list.add(new Contribution(e.getKey(), e.getValue(), percent));
        }
        list.sort(Comparator.comparingDouble(Contribution::value).reversed());
        return list;
    }

    /** 名次 → 該筆結果的分數明細,給結果頁每一筆的「分數明細」使用。 */
    public static Map<Integer, List<Contribution>> details(List<SearchResult> results) {
        Map<Integer, List<Contribution>> details = new HashMap<>();
        for (SearchResult r : results) {
            details.put(r.getRank(), contributions(r));
        }
        return details;
    }

    /** 網址 → 在 Tavily 原始結果中的排名(從 1 開始),給比較頁計算名次變化。 */
    public static Map<String, Integer> ranks(Map<String, String> tavily) {
        Map<String, Integer> ranks = new HashMap<>();
        int rank = 1;
        for (String url : tavily.keySet()) {
            ranks.put(url, rank++);
        }
        return ranks;
    }
}
