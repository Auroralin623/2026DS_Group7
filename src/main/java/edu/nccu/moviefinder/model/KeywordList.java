package edu.nccu.moviefinder.model;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Set;
import java.util.Locale;
import java.util.List;
import java.util.LinkedHashSet;

/**
 * 一次搜尋使用的關鍵字集合:使用者關鍵字(權重最高)+ 電影領域關鍵字 + 雜訊關鍵字(負權重)。
 * 每次搜尋都要建立新的實例,不可存成 Spring bean 的欄位,否則同時搜尋的使用者會互相污染。
 */
public class KeywordList {
    /** 使用者輸入的關鍵字權重,必須高於 keywords.csv 內的所有權重。 */
    public static final double USER_WEIGHT = 5.0;

    private final ArrayList<Keyword> list = new ArrayList<>();

    public void add(Keyword k) {
        list.add(k);
    }

    public ArrayList<Keyword> getList() {
        return list;
    }

    /**
     * 不當成使用者關鍵字的詞:冠詞、介系詞這類每個網頁都有的字,以及「電影」本身。
     * 例如搜尋 "the best movies about dogs" 時,若 the 也用最高權重計分,排前面的只會是字數多的網頁。
     */
    private static final Set<String> FILLER_TERMS = Set.of(
            "a", "an", "the", "of", "and", "or", "in", "on", "at", "to", "for", "with", "about", "by", "from",
            "is", "are", "movie", "movies", "film", "films", "電影", "电影", "影片", "的",
            "映画", "영화", "фильм", "фильмы", "фильма");

    /**
     * 查詢字串裡要拿來計分的詞:轉成小寫、去掉頭尾的標點(例如 "cats!"、"「友情」")、
     * 去掉重複的詞和 FILLER_TERMS。如果去掉之後一個都不剩(例如只搜尋 "the movie"),就保留原本的詞。
     */
    public static List<String> userTerms(String query) {
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        if (query != null) {
            for (String raw : query.trim().split("\\s+")) {
                String term = raw.toLowerCase(Locale.ROOT)
                        .replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
                if (!term.isEmpty()) {
                    cleaned.add(term);
                }
            }
        }
        List<String> terms = new ArrayList<>();
        for (String term : cleaned) {
            if (!FILLER_TERMS.contains(term)) {
                terms.add(term);
            }
        }
        return terms.isEmpty() ? new ArrayList<>(cleaned) : terms;
    }

    /** 建立一次搜尋的初始關鍵字:查詢字串的每個詞,加上 keywords.csv 的內容。 */
    public static KeywordList defaultsFor(String query) {
        KeywordList kws = new KeywordList();
        for (String term : userTerms(query)) {
            kws.add(new Keyword(term, USER_WEIGHT));
        }
        try (InputStream in = KeywordList.class.getResourceAsStream("/keywords.csv");
             BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split(",");
                kws.add(new Keyword(parts[0].trim(), Double.parseDouble(parts[1].trim())));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read keywords.csv", e);
        }
        return kws;
    }
}
