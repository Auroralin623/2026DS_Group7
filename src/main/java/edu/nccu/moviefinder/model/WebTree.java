package edu.nccu.moviefinder.model;

import java.io.IOException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 一個網站:根節點是搜尋結果頁,子節點是爬到的子網頁。 */
public class WebTree {
    private static final Logger log = LoggerFactory.getLogger(WebTree.class);

    /** 標題說明這是電影相關網頁時,整個網站的分數乘上這個倍數。 */
    public static final double TITLE_FILM_FACTOR = 3.0;

    /**
     * 標題裡代表「這一頁在談電影」的字。內文的電影用語常常只是網站選單(每一頁都有「電影」分類),
     * 標題比較可靠:搜尋「攝護腺癌」時,標題寫「紀錄片《慢慢來》入選電影節」的才是使用者要的結果。
     * 不算《》:中文新聞也用它標示書名、節目名稱。不算「導演」「劇情」:常出現在電視劇和一般新聞的標題。
     */
    private static final Pattern FILM_TITLE = Pattern.compile(
            "電影|电影|影評|影评|紀錄片|纪录片|影展|片單|片单"
                    + "|\\b(?:films?|movies?|documentar(?:y|ies))\\b"
                    + "|映画|영화|фильм",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final WebNode root;
    private double titleFactor = 1.0;

    public WebTree(WebNode root) {
        this.root = root;
    }

    /** 標題是電影相關時回傳 TITLE_FILM_FACTOR,否則回傳 1。沒有標題(或標題就是網址)時無從判斷,回傳 1。 */
    public static double titleFactor(WebPage page) {
        String title = page.getTitle();
        if (title == null || title.isBlank() || title.equals(page.getUrl())) {
            return 1.0;
        }
        return FILM_TITLE.matcher(title).find() ? TITLE_FILM_FACTOR : 1.0;
    }

    /**
     * 後序走訪:先算完所有子節點,再算自己。
     * 單一網頁抓取失敗(IOException)時,該頁以 0 分計,不可中斷整棵樹。
     */
    public void setPostOrderScore(KeywordList kws) {
        setPostOrderScore(root, kws);
        titleFactor = titleFactor(root.getWebPage());
    }

    private void setPostOrderScore(WebNode node, KeywordList kws) {
        for (WebNode child : node.getChildren()) {
            setPostOrderScore(child, kws);
        }

        try {
            node.getWebPage().setScore(kws);
        } catch (IOException e) {
            log.warn("Failed to score webpage {}: {}", node.getWebPage().getUrl(), e.getMessage());
        }
        node.setNodeScore();
    }

    /**
     * Euler Tour 印出樹狀結構。每個節點一行,以 getDepth() × 2 個空白縮排,
     * 內容包含網址、節點分數,以及每個關鍵字的次數(Stage 2 規定要輸出)。
     */
    public void eulerPrintTree() {
        eulerPrintTree(root);
    }

    private void eulerPrintTree(WebNode node) {
        String indentation = "  ".repeat(node.getDepth());
        System.out.printf("%s%s score=%.1f counts=%s%n",
                indentation,
                node.getWebPage().getUrl(),
                node.getNodeScore(),
                node.getWebPage().getCounts());
        for (WebNode child : node.getChildren()) {
            eulerPrintTree(child);
        }
    }

    /** 網站總分 = 根節點分數 × 標題倍數。 */
    public double getTotalScore() {
        return root.getNodeScore() * titleFactor;
    }

    /** setPostOrderScore 算出的標題倍數;還沒計分(例如假資料)時是 1。 */
    public double getTitleFactor() {
        return titleFactor;
    }

    public WebNode getRoot() {
        return root;
    }
}
