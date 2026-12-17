package edu.nccu.moviefinder.service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import edu.nccu.moviefinder.model.Keyword;
import java.util.HashMap;
import edu.nccu.moviefinder.model.WebNode;
import edu.nccu.moviefinder.model.KeywordList;
import edu.nccu.moviefinder.model.SearchResult;
import edu.nccu.moviefinder.model.WebPage;
import edu.nccu.moviefinder.model.WebTree;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;

/**
 * 串起整個搜尋流程:補字 → 搜尋 → 建樹 → 計分 → 排序 → 找新關鍵字 → 第二輪。
 * 這是 singleton,所以 KeywordList 必須是方法內的區域變數,不可放在欄位。
 */
@Service
public class SearchService {

    private static final Logger logger =
            LoggerFactory.getLogger(SearchService.class);

    public static final int MAX_ROUND = 2;
    /** 同時找子網頁的網站數。 */
    private static final int BUILD_THREADS = 12;
    /** 一輪中找子網頁的時間上限。 */
    private static final long BUILD_TIMEOUT_SECONDS = 8;

    protected final KeywordExpander expander;
    protected final GoogleQuery googleQuery;
    protected final SubLinkCrawler crawler;
    protected final PagePrefetcher prefetcher;
    protected final Ranker ranker;

    /** AI 重新排序;沒有注入(測試)或沒有金鑰時不使用。 */
    private AiReranker reranker;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReranker(AiReranker reranker) {
        this.reranker = reranker;
    }

    public SearchService(KeywordExpander expander, GoogleQuery googleQuery,
                         SubLinkCrawler crawler, PagePrefetcher prefetcher, Ranker ranker) {
        this.expander = expander;
        this.googleQuery = googleQuery;
        this.crawler = crawler;
        this.prefetcher = prefetcher;
        this.ranker = ranker;
    }

    /**
     * 回傳依分數排序的結果,rank 從 1 開始,最多跑 MAX_ROUND 輪。
     * 單一網站失敗時略過該網站,不可讓整次搜尋失敗。
     * 搜尋引擎整個無法使用時(GoogleQuery 丟出 IOException 或 IllegalStateException),
     * 丟出 SearchUnavailableException,讓介面顯示錯誤訊息而不是「沒有找到結果」。
     */
    
public ArrayList<SearchResult> search(String q) {

    ArrayList<SearchResult> results = new ArrayList<>();

    if (q == null || q.isBlank()) {
        return results;
    }

    q = q.trim();

    // 只有標點或表情符號(例如 "!!!")時沒有可以計分的詞,不必花額度去搜尋
    if (KeywordList.userTerms(q).isEmpty()) {
        return results;
    }

    // 1. 建立本次搜尋專用的關鍵字清單
    KeywordList kws = KeywordList.defaultsFor(q);

    // 2. 擴充原始查詢
    List<String> queries = expander.expand(q);

    // 3. 執行第一輪搜尋
    List<WebTree> trees = runRound(queries, kws);

    // 4. 取得排名前五名的首頁
    List<WebPage> topPages = new ArrayList<>();

    for (int i = 0; i < Math.min(5, trees.size()); i++) {
        topPages.add(trees.get(i).getRoot().getWebPage());
    }

    // 5. 使用 TF-IDF 找出新關鍵字
    List<Keyword> derived = expander.deriveKeywords(topPages, q);
saveRelatedKeywords(q, derived);
    // 6. 有新關鍵字才執行第二輪
    if (MAX_ROUND > 1 && !derived.isEmpty()) {

        StringBuilder expandedQuery = new StringBuilder(q);

        // 新關鍵字只用來擴大搜尋範圍,不加進計分用的 kws。
        // 它們多半是片名或人名,拿來計分會讓只提到那個名字的網頁排到前面(主題偏移)。
        for (Keyword keyword : derived) {
            expandedQuery.append(" ").append(keyword.getName());
        }

        List<String> secondQueries =
                expander.expand(expandedQuery.toString());

        List<WebTree> secondTrees = runRound(secondQueries, kws);

      
// 7. 合併兩輪結果，依標準化網址去重
LinkedHashMap<String, WebTree> merged =
        new LinkedHashMap<>();

for (WebTree tree : trees) {
    String url = tree.getRoot().getWebPage().getUrl();
    merged.put(normalizeUrl(url), tree);
}

for (WebTree tree : secondTrees) {
    String url = tree.getRoot().getWebPage().getUrl();
    merged.put(normalizeUrl(url), tree);
}

trees = new ArrayList<>(merged.values());


        // 8. 兩輪用的是同一組關鍵字,每個網頁在各自那一輪已經計過分,不必再算一次。
        //    (以前新關鍵字會加進計分,才需要重算;重算會讓計分的時間變成兩倍。)

        // 9. 使用 QuickSort 重新排序
        ranker.sort(trees);
    }

    // 10. 整個網站都沒提到使用者關鍵字的結果不列出(例如第二輪帶進來的無關網頁、抓取失敗的網頁)
    trees = keepTreesMentioning(q, trees);

    // 11. 同一個網站上標題完全相同的結果只留分數最高的一筆(同一篇文章的不同網址)
    trees = dropRepeatedTitlesOnSameSite(trees);

    // 同一篇文章放在同一個網站的不同子網域(例如繁體版 tc. 和簡體版 www.)只留分數最高的一筆
    trees = dropSameArticleOnSiblingSites(trees);

    // 標題註明是舞台劇、歌曲、小說等其他作品的條目不列出(例如「友情(日本舞台劇)」)
    trees = dropOtherKindsOfWork(trees);

    // 幾乎沒有電影用語的網站不列出(例如只是在談「友情」這個詞的百科條目)
    trees = keepTreesAboutFilms(q, kws, trees);

    // 主頁沒抓到內文的網站是 0 分,列出來只會看到一排 0,不列出
    trees = dropUnscoredTrees(trees);

    // 12. 將網站樹轉換成 SearchResult
    for (int i = 0; i < trees.size(); i++) {

        WebTree tree = trees.get(i);
        WebPage page = tree.getRoot().getWebPage();

        results.add(new SearchResult(
                i + 1,
                page.getTitle(),
                page.getUrl(),
                tree.getTotalScore(),
                calculateBreakdown(tree, kws),
                tree
        ));
    }

    // 13. AI 重新排序關鍵字排名的前幾名
    return rerankWithAi(q, results);
}

    /**
     * 把關鍵字排名的前 reranker.getTopN() 名交給 AI 重新排序,後面的名次照舊接在後面。
     * 每筆結果保留原本的關鍵字名次(keywordRank),頁面和評估可以比較兩種排名。
     * 沒有金鑰或呼叫失敗時,回傳原本的關鍵字排名,搜尋不會因此失敗。
     */
    protected ArrayList<SearchResult> rerankWithAi(String q, ArrayList<SearchResult> results) {
        if (reranker == null || !reranker.isEnabled() || results.size() <= 1) {
            return results;
        }
        int n = Math.min(reranker.getTopN(), results.size());
        List<WebPage> pages = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            pages.add(results.get(i).getTree().getRoot().getWebPage());
        }
        double[] scores;
        try {
            scores = reranker.score(q, pages);
        } catch (IOException | RuntimeException e) {
            logger.warn("AI rerank failed, keeping the keyword ranking: {}", e.getMessage());
            return results;
        }

        List<SearchResult> top = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            top.add(results.get(i).withAiRank(i + 1, scores[i]));
        }
        // AI 相關度高的在前;相同時依關鍵字名次。仍是自己實作的 QuickSort
        ranker.sort(top, java.util.Comparator
                .comparingDouble((SearchResult r) -> r.getAiScore()).reversed()
                .thenComparingInt(SearchResult::getKeywordRank));

        ArrayList<SearchResult> reranked = new ArrayList<>();
        for (SearchResult r : top) {
            reranked.add(r.withAiRank(reranked.size() + 1, r.getAiScore()));
        }
        for (int i = n; i < results.size(); i++) {
            reranked.add(results.get(i));
        }
        return reranked;
    }


    /**
     * 標題括號裡註明「這不是電影」的字。百科類網站用括號區分同名的作品:
     * 「友情(日本舞台劇)」「Animals (Pink Floyd album)」。這些頁面會把搜尋字重複很多次,
     * 分數很高,但使用者要找的是電影。括號裡同時有 film、電影 的(例如 musical film)不算。
     */
    private static final java.util.regex.Pattern OTHER_WORK_IN_TITLE = java.util.regex.Pattern.compile(
            "[(（]([^()（）]*(?:舞台劇|舞台剧|兒童劇|儿童剧|話劇|话剧|音樂劇|音乐剧|歌曲|單曲|单曲|專輯|专辑|小說|小说|漫畫|漫画|遊戲|游戏"
                    + "|\\b(?:song|album|novel|band|play|musical|soundtrack|video game)\\b)[^()（）]*)[)）]",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern FILM_WORD = java.util.regex.Pattern.compile(
            "film|movie|電影|电影", java.util.regex.Pattern.CASE_INSENSITIVE);

    static boolean isAnotherKindOfWork(String title) {
        if (title == null) {
            return false;
        }
        java.util.regex.Matcher matcher = OTHER_WORK_IN_TITLE.matcher(title);
        while (matcher.find()) {
            if (!FILM_WORD.matcher(matcher.group(1)).find()) {
                return true;
            }
        }
        return false;
    }

    /** 去掉標題註明是其他種類作品的網站,順序不變。 */
    protected List<WebTree> dropOtherKindsOfWork(List<WebTree> trees) {
        List<WebTree> kept = new ArrayList<>();
        for (WebTree tree : trees) {
            if (!isAnotherKindOfWork(tree.getRoot().getWebPage().getTitle())) {
                kept.add(tree);
            }
        }
        return kept;
    }

    /** 電影用語(keywords.csv 裡權重為正的字)至少要佔網站分數的這個比例,否則不列出。 */
    static final double MIN_FILM_SHARE = 0.05;
    /** 分數低於這個數字的網站不檢查(相當於使用者關鍵字出現不到 10 次)。 */
    static final double MIN_SCORE_TO_CHECK_FILM_SHARE = 50.0;

    /**
     * 只留下分數裡有一定比例來自電影用語的網站,順序不變。
     * 使用者關鍵字的權重最高,所以一頁只要把那個詞講很多次就能拿高分,即使它和電影無關。
     * 實測中被擋掉的是百科的「友情(人類情感)」這類條目(電影用語佔 4%),電影清單多在 10% 以上。
     * 使用者搜尋的字本身就是電影用語時(例如搜尋 review)無法區分,不套用。
     * 比例用「次數 × 權重」計算(countBreakdown),不用排名分數:排名分數的次數效果會遞減,
     * 把詞講很多次的頁面比例會被拉近,門檻就要重調。
     */
    protected List<WebTree> keepTreesAboutFilms(String q, KeywordList kws, List<WebTree> trees) {
        java.util.Set<String> userTerms = new java.util.HashSet<>(KeywordList.userTerms(q));
        java.util.Set<String> filmTerms = new java.util.HashSet<>();
        for (Keyword keyword : kws.getList()) {
            if (keyword.getWeight() > 0 && keyword.getWeight() < KeywordList.USER_WEIGHT) {
                if (userTerms.contains(keyword.getName())) {
                    return trees;
                }
                filmTerms.add(keyword.getName());
            }
        }
        if (filmTerms.isEmpty()) {
            return trees;
        }
        List<WebTree> kept = new ArrayList<>();
        for (WebTree tree : trees) {
            double total = 0.0;
            double film = 0.0;
            for (var entry : countBreakdown(tree, kws).entrySet()) {
                if (entry.getValue() > 0) {
                    total += entry.getValue();
                    if (filmTerms.contains(entry.getKey())) {
                        film += entry.getValue();
                    }
                }
            }
            // 分數很低的網站多半是內文抓不完整,排在最後面也不影響閱讀,不必排除
            if (total < MIN_SCORE_TO_CHECK_FILM_SHARE || film / total >= MIN_FILM_SHARE) {
                kept.add(tree);
            }
        }
        return kept;
    }

    /** 只留下根頁或任一子網頁至少出現一次使用者關鍵字的網站,順序不變。 */
    protected List<WebTree> keepTreesMentioning(String q, List<WebTree> trees) {
        // 和計分用的是同一組詞(KeywordList.userTerms),counts 才查得到
        String[] terms = KeywordList.userTerms(q).toArray(new String[0]);
        List<WebTree> kept = new ArrayList<>();
        for (WebTree tree : trees) {
            if (mentions(tree.getRoot(), terms)) {
                kept.add(tree);
            }
        }
        return kept;
    }

    /** 標題結尾的網站名稱前面的分隔符號:「郁芳 - 維基百科」「影評 | 如履的電影筆記」。 */
    private static final java.util.regex.Pattern SITE_NAME_SEPARATOR =
            java.util.regex.Pattern.compile("\\s+[-|–—]\\s+|｜");

    /**
     * 標題去掉結尾的網站名稱:「郁芳 - 维基百科，自由的百科全书」→「郁芳」。
     * 同一篇條目的簡體版和繁體版只差在網站名稱的寫法,去掉後才認得出是同一篇。
     */
    static String articleTitle(String title) {
        java.util.regex.Matcher matcher = SITE_NAME_SEPARATOR.matcher(title);
        int lastSeparator = -1;
        while (matcher.find()) {
            lastSeparator = matcher.start();
        }
        String article = lastSeparator > 0 ? title.substring(0, lastSeparator).trim() : title;
        return article.isEmpty() ? title : article;
    }

    /** trees 已依分數由高到低排序,所以每組重複中留下的是分數最高的那一筆。 */
    protected List<WebTree> dropRepeatedTitlesOnSameSite(List<WebTree> trees) {
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        List<WebTree> kept = new ArrayList<>();
        for (WebTree tree : trees) {
            WebPage page = tree.getRoot().getWebPage();
            String title = page.getTitle() == null ? "" : page.getTitle().trim().toLowerCase(java.util.Locale.ROOT);
            // 沒有標題(或標題就是網址)時無從判斷,一律保留
            if (title.isEmpty() || title.equals(page.getUrl().toLowerCase(java.util.Locale.ROOT))
                    || seen.add(siteOf(page.getUrl()) + "\n" + articleTitle(title))) {
                kept.add(tree);
            }
        }
        return kept;
    }

    /** 去掉總分剛好是 0 的網站(主頁沒抓到內文)。負分的網站是訂票、購物類,照常列出。 */
    protected List<WebTree> dropUnscoredTrees(List<WebTree> trees) {
        List<WebTree> kept = new ArrayList<>();
        for (WebTree tree : trees) {
            if (tree.getTotalScore() != 0.0) {
                kept.add(tree);
            }
        }
        return kept;
    }

    /** 路徑至少這麼長才比對。"/blog"、"/about" 這種每個子網域都有的短路徑不代表同一篇文章。 */
    static final int MIN_ARTICLE_PATH_LENGTH = 15;

    /**
     * 主網域相同、路徑也相同、只有子網域不同的結果,只留第一筆(trees 已依分數排序)。
     * 例如 tc.tgcchinese.org/article/11-movies-male-friendship(繁體)和
     * www.tgcchinese.org/article/11-movies-male-friendship(簡體)是同一篇文章,
     * 標題用字不同,所以 dropRepeatedTitlesOnSameSite 認不出來。
     */
    protected List<WebTree> dropSameArticleOnSiblingSites(List<WebTree> trees) {
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        List<WebTree> kept = new ArrayList<>();
        for (WebTree tree : trees) {
            String key = articleKey(canonicalUrlOf(tree.getRoot().getWebPage().getUrl()));
            if (key == null || seen.add(key)) {
                kept.add(tree);
            }
        }
        return kept;
    }

    /**
     * 網頁宣告的正式網址(<link rel="canonical">),沒有時用原網址。
     * 維基百科的繁體頁(/zh-tw/貓的報恩)和簡體頁(/zh-cn/猫的报恩)標題用字不同,但正式網址相同。
     */
    protected String canonicalUrlOf(String url) {
        String canonical = WordCounter.canonicalUrlOf(url);
        return canonical == null ? url : canonical;
    }

    /** 維基百科中文的語言變體路徑:/zh-tw/、/zh-cn/、/zh-hant/… 都是同一篇條目,和 /wiki/ 相同。 */
    private static final java.util.regex.Pattern WIKIPEDIA_VARIANT_PATH =
            java.util.regex.Pattern.compile("^/zh(-[a-z]+)?/");

    /**
     * 主網域加上路徑和參數;路徑太短或網址無法解析時回傳 null,表示不比對。
     * 路徑先解碼,%E7%8C%AB 和「猫」視為相同。
     */
    static String articleKey(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            String host = uri.getHost();
            String path = uri.getPath();
            if (host == null || path == null) {
                return null;
            }
            path = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
            boolean wikipedia = mainDomain(host).equals("wikipedia.org");
            if (wikipedia) {
                path = WIKIPEDIA_VARIANT_PATH.matcher(path).replaceFirst("/wiki/");
            }
            // 維基百科的每個路徑都是一篇條目,不論長短都比對。
            // 其他網站用位元組數:英文路徑和以前一樣算字數,中文路徑不會因為解碼後變短而被略過
            if (!wikipedia && path.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < MIN_ARTICLE_PATH_LENGTH) {
                return null;
            }
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            return mainDomain(host) + path + query;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** en.wikipedia.org → wikipedia.org;news.example.com.tw → example.com.tw。 */
    static String mainDomain(String host) {
        String[] labels = host.toLowerCase(java.util.Locale.ROOT).split("\\.");
        int n = labels.length;
        if (n <= 2) {
            return String.join(".", labels);
        }
        boolean countryWithCategory = labels[n - 1].length() == 2
                && java.util.Set.of("com", "co", "org", "net", "edu", "gov", "ac", "idv").contains(labels[n - 2]);
        int keep = countryWithCategory ? 3 : 2;
        return String.join(".", java.util.Arrays.copyOfRange(labels, Math.max(0, n - keep), n));
    }

    private static String siteOf(String url) {
        try {
            String host = java.net.URI.create(url).getHost();
            return host == null ? url : host.toLowerCase(java.util.Locale.ROOT).replaceFirst("^www\\.", "");
        } catch (IllegalArgumentException e) {
            return url;
        }
    }

    private boolean mentions(WebNode node, String[] terms) {
        for (String term : terms) {
            if (node.getWebPage().getCounts().getOrDefault(term, 0) > 0) {
                return true;
            }
        }
        for (WebNode child : node.getChildren()) {
            if (mentions(child, terms)) {
                return true;
            }
        }
        return false;
    }

    /** 跑一輪:對每個查詢字串搜尋,以網址去重後建樹,呼叫 prefetcher.prefetch,再計分、排序。 */
    protected List<WebTree> runRound(List<String> queries, KeywordList kws) {
        // 1. 收集所有查詢的結果，並依 URL 去重
    LinkedHashMap<String, String> results = new LinkedHashMap<>();
    java.util.HashSet<String> seenUrls = new java.util.HashSet<>();

    for (String query : queries) {
        try {
            LinkedHashMap<String, String> found = googleQuery.query(query);

            for (var entry : found.entrySet()) {
    String normalizedUrl = normalizeUrl(entry.getKey());

    if (seenUrls.add(normalizedUrl)) {
        results.put(entry.getKey(), entry.getValue());
    }
}
        } catch (IOException | IllegalStateException e) {
            throw new SearchUnavailableException(
                "Tavily search is unavailable", e);
        }
    }

    // 2. 將每個搜尋結果建立成網站樹(同時進行,順序維持和搜尋結果相同)
    List<WebTree> trees = buildTrees(results);

    // 3. 預先抓取所有網頁內容
    prefetcher.prefetch(trees);

    // 4. 計算每棵網站樹的分數
    List<WebTree> scoredTrees = new ArrayList<>();

   for (WebTree tree : trees) {
    try {
        tree.setPostOrderScore(kws);
        scoredTrees.add(tree);
    } catch (RuntimeException e) {

         logger.warn("Failed to score tree: {}",
        tree.getRoot().getWebPage().getUrl(), e);
    }
}

    // 5. 使用 QuickSort 排序
    ranker.sort(scoredTrees);

    return scoredTrees;
    }

/** 移除不影響網頁內容的 URL 參數，作為去重依據。 */
protected String normalizeUrl(String url) {

    // 統一 HTTP 與 HTTPS，避免同一網頁重複出現
    if (url.startsWith("http://")) {
        url = "https://" + url.substring(7);
    }

    int fragmentIndex = url.indexOf('#');
    if (fragmentIndex >= 0) {
        url = url.substring(0, fragmentIndex);
    }

    int queryIndex = url.indexOf('?');

    if (queryIndex < 0) {
        return url;
    }

    String base = url.substring(0, queryIndex);
    String query = url.substring(queryIndex + 1);

    List<String> keptParams = new ArrayList<>();

    for (String param : query.split("&")) {
        String key = param.split("=", 2)[0]
                .toLowerCase(java.util.Locale.ROOT);

        if (key.startsWith("utm_")
                || key.equals("fbclid")
                || key.equals("gclid")) {
            continue;
        }

        if (base.startsWith("https://www.businessinsider.com/")
                && key.equals("op")) {
            continue;
        }

        if (!param.isEmpty()) {
            keptParams.add(param);
        }
    }

    if (keptParams.isEmpty()) {
        return base;
    }

    return base + "?" + String.join("&", keptParams);
}

    /**
     * 同時建立所有網站樹。buildTree 要連到每個網站找子網頁,一個接一個做的話,
     * 三十個網站就要等三十次,所以改用執行緒池一起做。
     * 回傳的順序和 results 相同。超過時間上限還沒找完子網頁的網站,保留只有根節點的樹;
     * 建樹失敗的網站略過。
     */
    protected List<WebTree> buildTrees(LinkedHashMap<String, String> results) {
        List<WebTree> trees = new ArrayList<>();
        if (results.isEmpty()) {
            return trees;
        }

        List<Map.Entry<String, String>> entries = new ArrayList<>(results.entrySet());
        List<Callable<WebTree>> tasks = new ArrayList<>();
        for (Map.Entry<String, String> entry : entries) {
            tasks.add(() -> buildTree(entry.getKey(), entry.getValue()));
        }

        ExecutorService executor = Executors.newFixedThreadPool(
                Math.min(BUILD_THREADS, tasks.size()));
        try {
            List<Future<WebTree>> futures = executor.invokeAll(
                    tasks, BUILD_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            for (int i = 0; i < futures.size(); i++) {
                String url = entries.get(i).getKey();
                String title = entries.get(i).getValue();
                try {
                    trees.add(futures.get(i).get());
                } catch (CancellationException e) {
                    // 來不及找完子網頁:仍保留這個網站,只是沒有子網頁
                    trees.add(new WebTree(new WebNode(newPage(url, title))));
                } catch (ExecutionException e) {
                    logger.warn("Failed to build tree for {}", url, e.getCause());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            executor.shutdownNow();
        }

        return trees;
    }

    /** 網址路徑有 /search/、/tag/、/tags/、/label/、/hashtag/,或帶有搜尋參數(q=、s=、query=…)。 */
    private static final java.util.regex.Pattern LISTING_URL = java.util.regex.Pattern.compile(
            "/(?:search|tags?|label|hashtag)(?:/|$)|[?&](?:q|s|query|keyword|search)=",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * 網站內的搜尋結果頁或標籤頁(例如 ctwant.com/search/攝護腺癌、vocus.cc/tags/林柏宏)。
     * 這種頁面列出很多篇文章的標題,它的子網頁又是其他關鍵字的搜尋頁,每一頁都重複出現搜尋的詞,
     * 加起來會比主頁本身還多分。搜尋「攝護腺癌」時,新聞網站的搜尋頁因此排在唯一的電影結果前面。
     * 只看網址的路徑和參數,網域名稱裡的 search(例如 search.example.com)不算。
     */
    static boolean isListingPage(String url) {
        if (url == null) {
            return false;
        }
        try {
            java.net.URI uri = java.net.URI.create(url);
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            return LISTING_URL.matcher(path + query).find();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * 把一個網站建成 WebTree(根節點 + 最多 maxLinks 個子節點)。
     * 標題看不出和電影有關的搜尋頁、標籤頁(isListingPage)不找子網頁:它的子網頁是別的搜尋結果,
     * 不是這個網站談同一個主題的證據。電影網站自己的標籤頁(例如「Cooking movies | Best and New films」)照常展開。
     * 任何網站的子網頁如果是搜尋頁、標籤頁,也不加進樹裡。
     */
    protected WebTree buildTree(String url, String title) {
      // 1. 建立首頁，並包成根節點
    WebPage rootPage = newPage(url, title);
    WebNode root = new WebNode(rootPage);

    // 2. 建立網站樹
    WebTree tree = new WebTree(root);

    // 標題看不出和電影有關的搜尋頁、標籤頁只看主頁本身,不找子網頁
    if (isListingPage(url) && WebTree.titleFactor(rootPage) == 1.0) {
        return tree;
    }

    try {
        // 3. 呼叫 B 的爬蟲，取得子網頁網址
        List<String> links = crawler.getSubLinks(url);

        // 4. 把子網頁加入根節點
        for (String link : links) {
            // 搜尋頁、標籤頁不當子網頁:它們把搜尋的詞列出幾十次,一篇普通新聞會因為連到
            // tw.news.yahoo.com/tag/攝護腺癌 這種頁面就排到第一名
            if (isListingPage(link)) {
                continue;
            }
            WebPage childPage = newPage(link, link);
            WebNode childNode = new WebNode(childPage);
            root.addChild(childNode);
        }

    } catch (IOException e) {
        // 找不到子網頁時，保留只有根節點的樹
    }

    // 5. 回傳整棵樹
    return tree;
    }
    /**
     * 和查詢相關的關鍵字,顯示在結果頁的 Related Keywords。目前回傳空清單,頁面會隱藏這個區塊。
     * TODO(Member C、D): 接上 KeywordExpander.deriveKeywords 的結果。
     * 注意不要為此重跑一次搜尋,可以在 search 時保存結果,或改成由 search 一起回傳。
     */


/** 計算整棵網站樹中每個關鍵字的分數貢獻。 */
protected HashMap<String, Double> calculateBreakdown(
        WebTree tree, KeywordList kws) {

    HashMap<String, Double> breakdown = new HashMap<>();

    // 標題倍數作用在整個網站上,每個關鍵字的貢獻一起乘上去,加總才會等於總分
    accumulateBreakdown(tree.getRoot(), kws, tree.getTitleFactor(), breakdown, true);

    return breakdown;
}

/** 和 calculateBreakdown 相同,但每個關鍵字用「次數 × 權重」而不是排名用的 WebPage.termScore。 */
protected HashMap<String, Double> countBreakdown(WebTree tree, KeywordList kws) {
    HashMap<String, Double> breakdown = new HashMap<>();
    accumulateBreakdown(tree.getRoot(), kws, 1.0, breakdown, false);
    return breakdown;
}

/** 遞迴累加每個節點的關鍵字分數。 */
private void accumulateBreakdown(
        WebNode node,
        KeywordList kws,
        double discount,
        HashMap<String, Double> breakdown,
        boolean rankingScore) {

    WebPage page = node.getWebPage();

    for (Keyword keyword : kws.getList()) {
        String name = keyword.getName();

        int count = page.getCounts().getOrDefault(name, 0);

        double perPage = rankingScore
                ? WebPage.termScore(count, keyword.getWeight())
                : count * keyword.getWeight();
        double contribution = perPage * discount;

        breakdown.merge(name, contribution, Double::sum);
    }

    for (WebNode child : node.getChildren()) {
        // 子網頁的分數被上限壓低時,它底下每個關鍵字的貢獻等比例縮小,加總才會等於總分
        double full = child.getNodeScore();
        double counted = node.countedScore(child);
        double share = full == counted ? 1.0 : (full == 0.0 ? 0.0 : counted / full);

        accumulateBreakdown(
                child,
                kws,
                discount * WebNode.CHILD_DISCOUNT * share,
                breakdown,
                rankingScore);
    }
}


   public List<String> relatedKeywords(String q) {

    RequestAttributes request =
            RequestContextHolder.getRequestAttributes();

    if (request == null || q == null) {
        return List.of();
    }

    Object value = request.getAttribute(
            "movieFinder.related." + q.trim(),
            RequestAttributes.SCOPE_REQUEST
    );

    List<String> names = new ArrayList<>();

    if (value instanceof List<?> items) {
        for (Object item : items) {
            if (item instanceof String name) {
                names.add(name);
            }
        }
    }

    return names;
}
private void saveRelatedKeywords(
        String q, List<Keyword> derived) {

    List<String> names = new ArrayList<>();

    for (Keyword keyword : derived) {
        names.add(keyword.getName());
    }

    RequestAttributes request =
            RequestContextHolder.getRequestAttributes();

    if (request != null) {
        request.setAttribute(
                "movieFinder.related." + q.trim(),
                List.copyOf(names),
                RequestAttributes.SCOPE_REQUEST
        );
    }
}
    /** 所有 WebPage 都由此建立,測試時可覆寫成不連網的版本。 */
    protected WebPage newPage(String url, String title) {
        return new WebPage(url, title);
    }

    /** 未經重新排序的搜尋引擎結果(網址 → 標題),給 compare.html 使用。 */
    public LinkedHashMap<String, String> googleResults(String q) throws IOException {
        return googleQuery.query(q);
    }
}
