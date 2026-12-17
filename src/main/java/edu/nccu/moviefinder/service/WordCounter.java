package edu.nccu.moviefinder.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

/**
 * 負責抓取網頁內容並計算關鍵字出現次數。
 * 用空格分詞的語言(英文、法文、俄文…)採用完整單字比對;中文、日文、韓文等比對子字串。
 * 內文和關鍵字都先經過 NFKC 正規化,全形字和半形字視為相同。
 * 字串搜尋採用 Boyer-Moore 演算法，並支援跨輪內容快取與失敗網址不重試。
 */
public class WordCounter {

    private static final int MAX_CACHE_SIZE = 500;
    private static final ConcurrentHashMap<String, String> CONTENT_CACHE = new ConcurrentHashMap<>();
    /** 網頁自己宣告的正式網址(<link rel="canonical">)。同一篇文章的不同網址會指向同一個正式網址。 */
    private static final ConcurrentHashMap<String, String> CANONICAL_URLS = new ConcurrentHashMap<>();
    /** 抓取失敗的網址和失敗的時間。只在 FAILURE_MEMORY_MS 內不重試,之後會再試一次。 */
    private static final ConcurrentHashMap<String, Long> FAILED_AT = new ConcurrentHashMap<>();
    /** 記住失敗多久。太短會在同一次搜尋的兩輪裡重複等同一個壞網站,太長則網站恢復了也抓不到。 */
    static final long FAILURE_MEMORY_MS = 10 * 60 * 1000L;
    /**
     * 搜尋引擎(Tavily)替搜尋結果擷取的摘要。Tavily 會執行 JavaScript,所以靠瀏覽器產生內容的網站,
     * Jsoup 讀不到,Tavily 的摘要裡卻有內容。只有搜尋結果的主頁有,子網頁沒有。
     */
    private static final ConcurrentHashMap<String, String> SEARCH_ENGINE_TEXT = new ConcurrentHashMap<>();
    /** Jsoup 讀到的字數少於這個數字時,視為沒讀到內文(只有標題或「請啟用 JavaScript」),改用搜尋引擎的內文。 */
    static final int MIN_PAGE_TEXT_LENGTH = 200;

    private final String url;
    private volatile String content;
    /** content 正規化並轉成小寫的結果。每個關鍵字都要用,只轉一次;內文可能有幾十萬字,每次重轉很花時間。 */
    private volatile String lowerContent;
    private volatile String lowerContentSource;

    private String lowerContent() {
        String current = content;
        if (lowerContent == null || lowerContentSource != current) {
            lowerContent = TextScripts.normalize(current).toLowerCase(java.util.Locale.ROOT);
            lowerContentSource = current;
        }
        return lowerContent;
    }

    public WordCounter(String url) {
        this.url = url;
    }

    public WordCounter(String url, String content) {
        this.url = url;
        this.content = content;
    }

    /** 供測試或需要重置狀態時清除快取 */
    public static void clearCache() {
        CONTENT_CACHE.clear();
        CANONICAL_URLS.clear();
        FAILED_AT.clear();
        SEARCH_ENGINE_TEXT.clear();
    }

    /** 記下搜尋引擎替這個網址抓好的內文,Jsoup 讀不到內文時使用。 */
    public static void rememberSearchEngineText(String url, String text) {
        if (url == null || text == null || text.isBlank()) {
            return;
        }
        if (SEARCH_ENGINE_TEXT.size() >= MAX_CACHE_SIZE) {
            SEARCH_ENGINE_TEXT.clear();
        }
        SEARCH_ENGINE_TEXT.put(url, text);
    }

    /** 搜尋引擎替這個網址擷取的摘要;沒有時回傳 null。AI 重新排序時附在網站文字裡。 */
    public static String searchEngineTextOf(String url) {
        return url == null ? null : SEARCH_ENGINE_TEXT.get(url);
    }

    /**
     * Jsoup 讀到的內文太短(fetched 為 null 表示抓取失敗)且搜尋引擎有較長的內文時,回傳搜尋引擎的內文;
     * 否則回傳 null。
     */
    static String searchEngineTextFor(String url, String fetched) {
        if (url == null || (fetched != null && fetched.length() >= MIN_PAGE_TEXT_LENGTH)) {
            return null;
        }
        String text = SEARCH_ENGINE_TEXT.get(url);
        if (text == null || (fetched != null && text.length() <= fetched.length())) {
            return null;
        }
        return text;
    }

    /** 這個網址是否在不久前抓取失敗過。超過 FAILURE_MEMORY_MS 的紀錄會被清掉。 */
    static boolean failedRecently(String url, long now) {
        Long failedAt = FAILED_AT.get(url);
        if (failedAt == null) {
            return false;
        }
        if (now - failedAt >= FAILURE_MEMORY_MS) {
            FAILED_AT.remove(url, failedAt);
            return false;
        }
        return true;
    }

    static void rememberFailure(String url, long now) {
        if (FAILED_AT.size() >= MAX_CACHE_SIZE) {
            FAILED_AT.clear();
        }
        FAILED_AT.put(url, now);
    }

    public String fetchContent() throws IOException {
        if (content != null) {
            return content;
        }
        Document doc = Jsoup.connect(url)
                .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7")
                .timeout(4000)
                .get();
        String canonical = canonicalUrlIn(doc);
        if (canonical != null && url != null) {
            if (CANONICAL_URLS.size() >= MAX_CACHE_SIZE) {
                CANONICAL_URLS.clear();
            }
            CANONICAL_URLS.put(url, canonical);
        }
        this.content = doc.text();
        return this.content;
    }

    /** 網頁 <link rel="canonical"> 的絕對網址;沒有時回傳 null。 */
    static String canonicalUrlIn(Document doc) {
        String href = doc.select("link[rel=canonical]").attr("abs:href");
        return href.isBlank() ? null : href;
    }

    /** 抓過的網頁宣告的正式網址;沒抓過或網頁沒宣告時回傳 null。 */
    public static String canonicalUrlOf(String url) {
        return url == null ? null : CANONICAL_URLS.get(url);
    }

    public String getContent() throws IOException {
        if (content != null) {
            return content;
        }

        // 僅對正式的 WordCounter 實例啟用跨輪 URL 快取（避免影響測試中的匿名覆寫子類別）
        boolean useSharedCache = (this.getClass() == WordCounter.class) && (url != null && !url.isEmpty());

        if (useSharedCache) {
            if (failedRecently(url, System.currentTimeMillis())) {
                String fallback = searchEngineTextFor(url, null);
                if (fallback != null) {
                    this.content = fallback;
                    return fallback;
                }
                throw new IOException("Previously failed URL (skipped retry): " + url);
            }
            String cached = CONTENT_CACHE.get(url);
            if (cached != null) {
                this.content = cached;
                return cached;
            }
        }

        try {
            String fetched = fetchContent();
            if (useSharedCache) {
                String fallback = searchEngineTextFor(url, fetched);
                if (fallback != null) {
                    fetched = fallback;
                }
            }
            this.content = fetched;
            if (useSharedCache && fetched != null) {
                if (CONTENT_CACHE.size() >= MAX_CACHE_SIZE) {
                    CONTENT_CACHE.clear();
                }
                CONTENT_CACHE.put(url, fetched);
            }
            return fetched;
        } catch (IOException e) {
            // 被搜尋的時間上限中斷(執行緒被 interrupt)不是網站的問題,不記成失敗,下次搜尋還會再抓。
            if (useSharedCache && !Thread.currentThread().isInterrupted()) {
                rememberFailure(url, System.currentTimeMillis());
            }
            // 網站擋掉爬蟲或連線失敗時,搜尋引擎可能已經讀到內文
            String fallback = useSharedCache ? searchEngineTextFor(url, null) : null;
            if (fallback != null) {
                this.content = fallback;
                return fallback;
            }
            throw e;
        }
    }

    public int countKeyword(String keyword) {
        if (content == null || keyword == null || keyword.isEmpty()) {
            return 0;
        }

        String lowerKeyword = TextScripts.normalize(keyword).toLowerCase(java.util.Locale.ROOT);
        if (lowerKeyword.isEmpty()) {
            return 0;
        }
        String lowerContent = lowerContent();
        List<Integer> matches = boyerMooreSearchAll(lowerContent, lowerKeyword);
        if (TextScripts.anyMatchesInsideWords(lowerKeyword)) {
            // 中文、日文沒有空格;韓文的助詞直接接在名詞後面(고양이가),都不能要求完整單字
            return matches.size();
        }
        // 用空格分詞的語言要完整單字:cat 不算 category,кот 不算 котлета
        int count = 0;
        for (int idx : matches) {
            if (isWholeWord(lowerContent, idx, lowerKeyword.length())) {
                count++;
            }
        }
        return count;
    }

    private List<Integer> boyerMooreSearchAll(String text, String pattern) {
        List<Integer> matches = new ArrayList<>();
        int n = text.length();
        int m = pattern.length();
        if (m == 0 || n < m) {
            return matches;
        }

        Map<Character, Integer> badChar = new HashMap<>();
        for (int i = 0; i < m; i++) {
            badChar.put(pattern.charAt(i), i);
        }

        int s = 0;
        while (s <= (n - m)) {
            int j = m - 1;
            while (j >= 0 && pattern.charAt(j) == text.charAt(s + j)) {
                j--;
            }
            if (j < 0) {
                matches.add(s);
                s += m;
            } else {
                char badCharInText = text.charAt(s + j);
                int badCharShift = badChar.getOrDefault(badCharInText, -1);
                s += Math.max(1, j - badCharShift);
            }
        }
        return matches;
    }

    /** 前後都不是同一種單字的字元。用 code point 判斷,emoji 和 𝐜 這類兩個 char 的字才不會判斷錯。 */
    private boolean isWholeWord(String text, int start, int length) {
        if (start > 0 && TextScripts.isSpacedWordCharacter(text.codePointBefore(start))) {
            return false;
        }
        int end = start + length;
        if (end < text.length() && TextScripts.isSpacedWordCharacter(text.codePointAt(end))) {
            return false;
        }
        return true;
    }
}
