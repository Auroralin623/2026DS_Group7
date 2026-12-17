package edu.nccu.moviefinder.model;

import edu.nccu.moviefinder.service.WordCounter;
import java.io.IOException;
import java.util.HashMap;

/** 一個網頁:負責數關鍵字,並算出這一頁自己的分數。 */
public class WebPage {
    private final String url;
    private final String title;
    private final WordCounter counter;
    private HashMap<String, Integer> counts = new HashMap<>();
    private double score;

    public WebPage(String url, String title) {
        this(url, title, new WordCounter(url));
    }

    /** 測試用:傳入已有內容的 WordCounter,就不必連網。 */
    public WebPage(String url, String title, WordCounter counter) {
        this.url = url;
        this.title = title;
        this.counter = counter;
    }

    /** 假資料用:直接指定次數與分數,讓前端不必等後端完成。 */
    public static WebPage fixture(String url, String title, HashMap<String, Integer> counts, double score) {
        WebPage page = new WebPage(url, title, new WordCounter(url, ""));
        page.counts = counts;
        page.score = score;
        return page;
    }

    public void setScore(KeywordList kws) throws IOException {
        score = 0.0;
        counts = new HashMap<>();
        if (kws == null) {
            return;
        }

        HashMap<String, Integer> newCounts = new HashMap<>();
        double newScore = 0.0;
        for (Keyword keyword : kws.getList()) {
            int count = counter.countKeyword(keyword.getName());
            newCounts.put(keyword.getName(), count);
            newScore += termScore(count, keyword.getWeight());
        }
        counts = newCounts;
        score = newScore;
    }

    /**
     * 一個關鍵字在一頁裡的分數:weight × log2(1 + count)。
     * 出現 1 次 = 1 × weight,之後每多出現一倍才多 1 × weight(3 次 = 2 倍、7 次 = 3 倍、63 次 = 6 倍)。
     * 直接用 count × weight 時,把同一個詞列出幾十次的標籤頁、長篇文章會遠遠領先(長度偏差)。
     * SearchService 的分數明細也用這個公式,明細加總才會等於總分。
     */
    public static double termScore(int count, double weight) {
        if (count <= 0) {
            return 0.0;
        }
        return weight * Math.log(1 + count) / Math.log(2);
    }

    public String getUrl() {
        return url;
    }

    public String getTitle() {
        return title;
    }

    public double getScore() {
        return score;
    }

    public HashMap<String, Integer> getCounts() {
        return counts;
    }

    /** 網頁文字內容,供 KeywordExpander.deriveKeywords 使用。 */
    public String getContent() throws IOException {
        return counter.getContent();
    }
}
