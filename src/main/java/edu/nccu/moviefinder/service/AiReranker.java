package edu.nccu.moviefinder.service;

import edu.nccu.moviefinder.model.WebPage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 用 Cohere Rerank 判斷每個網站和「這個主題的電影」有多相關,回傳 0 到 1 的相關度。
 * 關鍵字計分只會數字出現幾次,分不出「醫療新聞提到某位導演」和「在談一部電影」;
 * 重新排序的模型會讀標題和內文的意思。
 *
 * 沒有設定 COHERE_API_KEY 時不啟用,搜尋照常只用關鍵字排名。
 * Cohere 試用金鑰免費,限制是每分鐘 10 次、每月 1,000 次;一次搜尋只呼叫一次。
 */
@Service
public class AiReranker {

    static final URI ENDPOINT = URI.create("https://api.cohere.com/v2/rerank");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    /** 每個網站送出的內文字數上限。內文開頭常是網站選單,所以另外附上 Tavily 擷取的摘要。 */
    static final int MAX_TEXT_CHARS = 800;

    private final String apiKey;
    private final String model;
    private final int topN;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final JsonMapper mapper = JsonMapper.builder().build();

    public AiReranker(@Value("${rerank.api-key:}") String apiKey,
                      @Value("${rerank.model:rerank-v5.0-fast}") String model,
                      @Value("${rerank.top-n:15}") int topN) {
        this.apiKey = apiKey;
        this.model = model;
        this.topN = topN;
    }

    /** 有金鑰才啟用。 */
    public boolean isEnabled() {
        return apiKey != null && !apiKey.isBlank();
    }

    /** 只重新排序關鍵字排名的前幾名:控制等待時間,也讓 AI 只在關鍵字已經挑過的網站裡選。 */
    public int getTopN() {
        return topN;
    }

    /**
     * 每個網站的相關度,順序和 pages 相同。
     * 呼叫失敗(沒有網路、金鑰錯誤、超過額度、回傳格式不對)時丟出 IOException,由呼叫端改用關鍵字排名。
     */
    public double[] score(String query, List<WebPage> pages) throws IOException {
        if (pages.isEmpty()) {
            return new double[0];
        }
        List<String> documents = new ArrayList<>();
        for (WebPage page : pages) {
            documents.add(document(page));
        }
        String body = mapper.writeValueAsString(requestBody(instruction(query), documents));
        return parse(post(body), pages.size());
    }

    /**
     * 送給模型的「查詢」。只送使用者打的字(例如「攝護腺癌」)時,模型會把醫療新聞排在最前面,
     * 所以寫成「這個主題的電影」,和使用者實際想找的東西一致。
     */
    static String instruction(String query) {
        String q = query.trim();
        return switch (QueryLanguage.of(q)) {
            case CHINESE -> "以「" + q + "」為主題的電影:電影介紹、影評、紀錄片或片單";
            case JAPANESE -> "「" + q + "」をテーマにした映画:作品紹介、レビュー、ドキュメンタリー、映画リスト";
            case KOREAN -> "'" + q + "'을(를) 주제로 한 영화: 영화 소개, 리뷰, 다큐멘터리, 영화 목록";
            default -> "Movies about " + q + ": film pages, reviews, documentaries or lists of films";
        };
    }

    /** 一個網站的文字:標題、網址、搜尋引擎的摘要、內文開頭。Cohere 建議用 YAML 格式傳結構化資料。 */
    static String document(WebPage page) {
        StringBuilder doc = new StringBuilder();
        doc.append("title: ").append(oneLine(page.getTitle())).append('\n');
        doc.append("url: ").append(page.getUrl()).append('\n');
        String snippet = WordCounter.searchEngineTextOf(page.getUrl());
        if (snippet != null && !snippet.isBlank()) {
            doc.append("summary: ").append(oneLine(snippet)).append('\n');
        }
        String text;
        try {
            text = page.getContent();
        } catch (IOException e) {
            text = null;
        }
        if (text != null && !text.isBlank()) {
            String line = oneLine(text);
            doc.append("text: ").append(line, 0, Math.min(line.length(), MAX_TEXT_CHARS)).append('\n');
        }
        return doc.toString();
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    Map<String, Object> requestBody(String query, List<String> documents) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("query", query);
        body.put("documents", documents);
        return body;
    }

    /**
     * Cohere 回傳 {"results":[{"index":2,"relevance_score":0.84}, ...]},依相關度排好。
     * 轉成和送出時相同順序的陣列;沒有回傳到的網站是 0。
     */
    double[] parse(String json, int count) throws IOException {
        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (JacksonException e) {
            throw new IOException("Cohere returned invalid JSON", e);
        }
        JsonNode results = root.path("results");
        if (!results.isArray()) {
            throw new IOException("Cohere response has no results");
        }
        double[] scores = new double[count];
        for (JsonNode item : results) {
            int index = item.path("index").asInt(-1);
            if (index >= 0 && index < count) {
                scores[index] = item.path("relevance_score").asDouble(0.0);
            }
        }
        return scores;
    }

    /** 送出請求並回傳 JSON。測試時覆寫,就不必連網。 */
    protected String post(String body) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Cohere request was interrupted", e);
        }
        if (response.statusCode() != 200) {
            throw new IOException(describeError(response.statusCode()));
        }
        return response.body();
    }

    static String describeError(int status) {
        return switch (status) {
            case 401 -> "Cohere rejected the API key (HTTP 401). Check COHERE_API_KEY.";
            case 429 -> "Too many Cohere requests (HTTP 429). Trial keys allow 10 per minute and 1,000 per month.";
            default -> "Cohere request failed (HTTP " + status + ").";
        };
    }
}
