package edu.nccu.moviefinder.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

/**
 * 負責從網頁中抓取同網域子網頁，限制最多指定數量，並過濾重複、# 錨點、Base Page 以及常見非網頁檔案。
 */
@Service
public class SubLinkCrawler {

    /** 常見的內文區塊,由最明確的開始找。#mw-content-text 是維基百科的內文。 */
    private static final List<String> CONTENT_SELECTORS = List.of(
            "article",
            "main, [role=main]",
            "#mw-content-text",
            "#content, #main-content, .entry-content, .post-content, .article-content, .article-body");
    /** 導覽列、頁首、頁尾、側邊欄:不算內文。 */
    private static final String CHROME_SELECTOR = "nav, header, footer, aside";

    private int maxLinks = 5;
    private final int maxDepth = 1;

    public SubLinkCrawler() {
        this.maxLinks = 5;
    }

    public SubLinkCrawler(int maxLinks) {
        this.maxLinks = maxLinks;
    }

    public List<String> getSubLinks(String url) throws IOException {
        Document doc = Jsoup.connect(url)
                .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .timeout(4000)
                .get();
        return extractLinks(doc, url);
    }

    public List<String> extractLinks(String html, String baseUrl) {
        if (html == null || html.isEmpty()) {
            return new ArrayList<>();
        }
        Document doc = Jsoup.parse(html, baseUrl);
        return extractLinks(doc, baseUrl);
    }

    public List<String> extractLinks(Document doc, String baseUrl) {
        List<String> validLinks = new ArrayList<>();
        if (doc == null || baseUrl == null) {
            return validLinks;
        }

        Set<String> seenUrls = new HashSet<>();
        // 先看內文裡的連結,數量不夠再用整頁的連結補滿(舊的做法)。
        // 重複的連結會被下面的 seenUrls 擋掉,所以直接把兩份接在一起即可。
        List<Element> links = new ArrayList<>(contentLinks(doc));
        links.addAll(doc.select("a[href]"));

        java.net.URI baseUri;
        try {
            baseUri = new java.net.URI(baseUrl);
        } catch (Exception e) {
            return validLinks;
        }
        String baseHost = baseUri.getHost();

        String normalizedBase = stripTrackingParams(baseUrl);
        normalizedBase = normalizedBase.endsWith("/") ? normalizedBase.substring(0, normalizedBase.length() - 1) : normalizedBase;

        for (Element link : links) {
            if (validLinks.size() >= maxLinks) {
                break;
            }

            String absUrl = link.absUrl("href");
            if (absUrl.isEmpty()) {
                continue;
            }

            // 去除 # 錨點與行銷追蹤參數
            int hashIdx = absUrl.indexOf('#');
            if (hashIdx != -1) {
                absUrl = absUrl.substring(0, hashIdx);
            }
            absUrl = stripTrackingParams(absUrl);

            if (absUrl.isEmpty() || seenUrls.contains(absUrl)) {
                continue;
            }

            // 檢查是否為起始網頁本身 (Base Page)
            String normalizedAbs = absUrl.endsWith("/") ? absUrl.substring(0, absUrl.length() - 1) : absUrl;
            if (normalizedAbs.equals(normalizedBase)) {
                continue;
            }

            // 同一頁的其他分頁或其他排序(只多了 ? 後面的參數):內容和起始網頁幾乎一樣,會被重複計分。
            // 起始網頁自己就靠參數區分內容時(例如 ?p=123、watch?v=…),參數不同就是不同的頁面,不套用。
            if (!normalizedBase.contains("?")
                    && withoutQuery(normalizedAbs).equals(withoutQuery(normalizedBase))) {
                continue;
            }

            // 過濾非網頁檔案與無電影內容的功能頁面
            String lowerUrl = absUrl.toLowerCase();
            // 分頁連結,以及維基類網站用 index.php?title=…&from=… 表示的「同一頁的另一種檢視」
            if (lowerUrl.matches(".*/page/\\d+/?(\\?.*)?$")
                    || lowerUrl.matches(".*[?&](page|paged|pagefrom|pageuntil|offset)=.*")
                    || lowerUrl.matches(".*/index\\.php\\?title=[^&]*&.*")) {
                continue;
            }
            if (lowerUrl.matches(".*\\.(jpg|jpeg|png|gif|webp|svg|pdf|zip|mp4|css|js)(\\?.*)?$")) {
                continue;
            }
            // 維基類網站每個段落旁的「編輯」連結,以及說明、維護用的頁面(Wikipedia:、Help:、Special: 等)
            if (lowerUrl.contains("action=edit")
                    || lowerUrl.matches(".*/wiki/(wikipedia|special|help|portal|template|talk|file|category):.*")) {
                continue;
            }
            // 作者介紹頁、隱私權與使用條款:常出現在文章區塊裡,但和文章主題無關
            if (lowerUrl.matches(".*/authors?/.*")
                    || lowerUrl.matches(".*[?&]author=.*")
                    || lowerUrl.matches(".*/[^/]*(privacy|cookie-policy|terms-of|terms-use|terms-and)[^/]*/?(\\?.*)?$")) {
                continue;
            }
            if (lowerUrl.matches(".*(/login|/signin|/signup|/register|/privacy|/terms|/cookie|/account)(/.*|\\?.*)?$")) {
                continue;
            }

            // 檢查是否同網域
            try {
                java.net.URI targetUri = new java.net.URI(absUrl);
                String targetHost = targetUri.getHost();
                if (targetHost != null && targetHost.equals(baseHost)) {
                    seenUrls.add(absUrl);
                    validLinks.add(absUrl);
                }
            } catch (Exception e) {
                // 忽略解析失敗的無效網址
            }
        }

        return validLinks;
    }

    private static String withoutQuery(String url) {
        int queryIdx = url.indexOf('?');
        String path = queryIdx == -1 ? url : url.substring(0, queryIdx);
        return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    /**
     * 文章內文裡的連結。網頁最前面的連結通常是導覽列(首頁、分類、登入),
     * 和這一頁的內容無關;內文裡提到的頁面才是這個網站「延伸出去的內容」。
     * 找不到內文區塊時回傳空清單,由呼叫端改用整頁的連結。
     */
    private List<Element> contentLinks(Document doc) {
        for (String selector : CONTENT_SELECTORS) {
            Elements regions = doc.select(selector);
            if (regions.isEmpty()) {
                continue;
            }
            List<Element> found = new ArrayList<>();
            for (Element link : regions.select("a[href]")) {
                // 內文區塊裡也可能包著選單或頁尾
                if (link.closest(CHROME_SELECTOR) == null) {
                    found.add(link);
                }
            }
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    /** 移除 utm_、fbclid、gclid 等追蹤參數，保留如 ?id=123 的正常頁面參數 */
    private String stripTrackingParams(String url) {
        int queryIdx = url.indexOf('?');
        if (queryIdx == -1) {
            return url;
        }
        String basePart = url.substring(0, queryIdx);
        String queryPart = url.substring(queryIdx + 1);
        List<String> keptParams = new ArrayList<>();
        for (String param : queryPart.split("&")) {
            String lowerParam = param.toLowerCase();
            if (!lowerParam.startsWith("utm_")
                    && !lowerParam.startsWith("fbclid=")
                    && !lowerParam.startsWith("gclid=")
                    && !lowerParam.startsWith("ref=")
                    && !lowerParam.startsWith("ir=")) {
                keptParams.add(param);
            }
        }
        return keptParams.isEmpty() ? basePart : basePart + "?" + String.join("&", keptParams);
    }
}