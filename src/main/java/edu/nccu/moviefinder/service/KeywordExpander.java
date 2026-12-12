package edu.nccu.moviefinder.service;

import edu.nccu.moviefinder.model.Keyword;
import edu.nccu.moviefinder.model.KeywordList;
import edu.nccu.moviefinder.model.WebPage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Expands a user's movie-related query and discovers useful terms from retrieved pages.
 *
 * Stage 1 uses a lightweight TF-IDF approach. It does not require an external NLP service
 * or an additional Maven dependency. Languages written with spaces (English, French,
 * Russian, Korean ...) are split into words; for a query written in Chinese or Japanese see
 * deriveChineseKeywords, which works without a dictionary.
 */
@Service
public class KeywordExpander {

    /** Host names are ASCII (or punycode), so their words stay ASCII. */
    private static final Pattern ENGLISH_WORD = Pattern.compile("[A-Za-z]{2,}");
    /**
     * A word in any language written with spaces: amélie, кошка, 고양이. Chinese, Japanese
     * and Thai are left out, because a whole sentence of them would look like one word.
     */
    private static final Pattern WORD = Pattern.compile(
            "[[\\p{L}\\p{M}]&&[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsThai}\\p{IsLao}\\p{IsKhmer}\\p{IsMyanmar}]]{2,}");
    private static final Pattern HAN_CHARACTER = Pattern.compile("\\p{IsHan}");
    private static final Pattern HANGUL_CHARACTER = Pattern.compile("\\p{IsHangul}");
    private static final int MAX_DERIVED_KEYWORDS = 3;
    /** Shorter words are almost always noise: "us" also matches the pronoun, "tv", "vs", ... */
    private static final int MIN_TERM_LENGTH = 3;
    private static final double MAX_DERIVED_WEIGHT = KeywordList.USER_WEIGHT * 0.8;

    private final Set<String> stopwords;
    /** The stopwords written in Chinese; checked by "contains" because Chinese has no word breaks. */
    private final List<String> chineseStopwords;

    public KeywordExpander() {
        this.stopwords = loadStopwords();
        List<String> chinese = new ArrayList<>();
        for (String word : stopwords) {
            if (HAN_CHARACTER.matcher(word).find()) {
                chinese.add(word);
            }
        }
        this.chineseStopwords = chinese;
    }

    /**
     * Adds movie-domain context to a query.
     * Example: "cat" -> ["cat movie", "movies about cat", "cat movie review"].
     * "movies about cat" asks for the theme. Without it the search engine tends to return
     * pages about one film whose title is the query (searching "animals" returned only
     * reviews of a film called Animals).
     * A query written in Chinese gets Chinese terms: "友情" -> ["友情 電影", "關於友情的電影", "友情 電影 影評"].
     */
    public List<String> expand(String q) {
        if (q == null || q.isBlank()) {
            return List.of();
        }

        String query = q.trim().replaceAll("\\s+", " ");
        return switch (QueryLanguage.of(query)) {
            // 中文查詢配中文的電影用語。配英文的 "movie" 時,搜尋引擎多半回英文網頁,
            // 內文沒有使用者輸入的中文字,計分後幾乎全部被濾掉(搜「友情」只剩 5 個網站)。
            // 日文、韓文、俄文也是同樣的道理。
            case CHINESE -> List.of(query + " 電影", "關於" + query + "的電影", query + " 電影 影評");
            case JAPANESE -> List.of(query + " 映画", query + "の映画", query + " 映画 レビュー");
            case KOREAN -> List.of(query + " 영화", query + "에 관한 영화", query + " 영화 리뷰");
            case RUSSIAN -> List.of(query + " фильм", "фильмы про " + query, query + " фильм обзор");
            // 沒有準備電影用語的語言(泰文、阿拉伯文…):保留一個原文查詢,才搜得到那個語言的網頁
            case OTHER -> List.of(query, query + " movie", "movies about " + query);
            case ENGLISH -> List.of(query + " movie", "movies about " + query, query + " movie review");
        };
    }

    /**
     * Extracts up to five useful English terms from the supplied pages using TF-IDF.
     *
     * Rules:
     * - stopwords and words from the original query are excluded;
     * - pages whose content cannot be fetched are skipped;
     * - returned weights are positive and strictly below KeywordList.USER_WEIGHT;
     * - results are ordered by their aggregated TF-IDF score (descending).
     */
    public List<Keyword> deriveKeywords(List<WebPage> topPages, String originalQuery) {
        if (topPages == null || topPages.isEmpty()) {
            return List.of();
        }

        QueryLanguage language = QueryLanguage.of(originalQuery == null ? "" : originalQuery);
        if (language == QueryLanguage.CHINESE) {
            return deriveChineseKeywords(topPages, originalQuery, HAN_QUERY_TERM, null);
        }
        if (language == QueryLanguage.JAPANESE) {
            // 日文的平假名多半是助詞(の、は、を),實詞是漢字和片假名(猫、ジブリ)
            return deriveChineseKeywords(topPages, originalQuery, JAPANESE_QUERY_TERM, KATAKANA_WORD);
        }

        Set<String> excludedTerms = new HashSet<>(stopwords);
        Set<String> queryTerms = tokenizeToSet(originalQuery);
        for (String queryTerm : queryTerms) {
            excludedTerms.addAll(singularAndPluralForms(queryTerm));
        }
        List<String> queryTermList = new ArrayList<>(queryTerms);

        List<Map<String, Integer>> documents = new ArrayList<>();
        Map<String, Integer> documentFrequency = new HashMap<>();

        for (WebPage page : topPages) {
            if (page == null) {
                continue;
            }

            final String content;
            try {
                content = TextScripts.normalize(page.getContent());
            } catch (IOException | RuntimeException e) {
                // A failed page should not prevent keyword extraction from other pages.
                continue;
            }

            if (content == null || content.isBlank()) {
                continue;
            }

            // 網站自己的名稱在每一頁都會出現很多次(elle、collider、wazaiii),不是主題相關的詞
            Set<String> excludedHere = new HashSet<>(excludedTerms);
            excludedHere.addAll(hostWords(page.getUrl()));
            Map<String, Integer> termFrequency = countTerms(content, excludedHere, queryTermList);
            if (termFrequency.isEmpty()) {
                continue;
            }

            documents.add(termFrequency);
            for (String term : termFrequency.keySet()) {
                documentFrequency.merge(term, 1, Integer::sum);
            }
        }

        if (documents.isEmpty()) {
            return List.of();
        }

        int documentCount = documents.size();
        Map<String, Double> totalScores = new HashMap<>();

        // TF-IDF: (1 + ln(term frequency)) * (ln((N + 1) / (df + 1)) + 1).
        // Sum each term's score across the retrieved pages.
        for (Map<String, Integer> document : documents) {
            for (Map.Entry<String, Integer> entry : document.entrySet()) {
                String term = entry.getKey();
                int frequency = entry.getValue();
                int docFrequency = documentFrequency.getOrDefault(term, 0);

                double tf = 1.0 + Math.log(frequency);
                double idf = Math.log((documentCount + 1.0) / (docFrequency + 1.0)) + 1.0;
                double tfIdf = tf * idf;

                totalScores.merge(term, tfIdf, Double::sum);
            }
        }

        if (totalScores.isEmpty()) {
            return List.of();
        }

        List<Map.Entry<String, Double>> rankedTerms = new ArrayList<>(totalScores.entrySet());
        rankedTerms.sort(
                Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue)
                        .reversed()
                        .thenComparing(Map.Entry::getKey));

        double maxScore = rankedTerms.get(0).getValue();
        int resultCount = Math.min(MAX_DERIVED_KEYWORDS, rankedTerms.size());
        List<Keyword> result = new ArrayList<>(resultCount);

        for (int i = 0; i < resultCount; i++) {
            Map.Entry<String, Double> entry = rankedTerms.get(i);
            double weight = MAX_DERIVED_WEIGHT * entry.getValue() / maxScore;

            // Guard against floating-point edge cases while preserving 0 < weight < USER_WEIGHT.
            weight = Math.max(0.000001, Math.min(MAX_DERIVED_WEIGHT, weight));
            result.add(new Keyword(entry.getKey(), weight));
        }

        return result;
    }

    /** Characters that almost never begin, end or sit inside a content word: 的, 是, 了, 在 ... */
    private static final String HAN_FUNCTION_CHARACTERS =
            "的是了在和與及有這那一不也都就而但為於著過被把對等中上下個們我你他她它之或很更最會能要讓到說從以其並所將還又只才給跟像吧嗎呢啊喔裡後前時來去年月日第各每此該些麼什沒已可因如果當";
    static final Pattern HAN_RUN = Pattern.compile("\\p{IsHan}{2,}");
    private static final Pattern HAN_QUERY_TERM = Pattern.compile("\\p{IsHan}+");
    /**
     * A katakana word (ストーリー, ジブリ); ー lengthens a katakana vowel. Katakana words are
     * loanwords written as one unit, so they are kept whole: cutting them into n-grams gave
     * リー and ター, pieces shared by ストーリー, カテゴリー, キャラクター, センター ...
     */
    private static final Pattern KATAKANA_WORD = Pattern.compile("[\\p{IsKatakana}ー]{2,}");
    private static final Pattern JAPANESE_QUERY_TERM =
            Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー]+");
    private static final int MIN_GRAM = 2;
    private static final int MAX_GRAM = 4;
    /** A candidate must appear on at least this many of the top pages, or it is one page's own wording. */
    private static final int MIN_PAGES_FOR_CHINESE_TERM = 2;

    /**
     * Related keywords for a query written in Chinese.
     *
     * Chinese has no spaces between words, so the pages cannot simply be split into words.
     * Instead every run of 2 to 4 Chinese characters is a candidate, and the same TF-IDF
     * score as for English picks the ones the top pages have in common. Candidates that
     * contain a function character (的, 是, 在 ...), a stopword or the query itself are
     * dropped, and a short candidate gives way to a longer one that contains it and is
     * nearly as frequent (so 好朋 loses to 好朋友). No dictionary is needed.
     */
    private List<Keyword> deriveChineseKeywords(
            List<WebPage> topPages, String originalQuery, Pattern queryTerm, Pattern wholeWord) {
        List<String> queryTerms = new ArrayList<>();
        Matcher queryMatcher = queryTerm.matcher(TextScripts.normalize(originalQuery));
        while (queryMatcher.find()) {
            queryTerms.add(queryMatcher.group());
            // ねこ 和 ネコ 是同一個詞,一個用平假名、一個用片假名
            queryTerms.add(hiraganaToKatakana(queryMatcher.group()));
        }

        List<Map<String, Integer>> documents = new ArrayList<>();
        Map<String, Integer> documentFrequency = new HashMap<>();
        Map<String, Integer> totalFrequency = new HashMap<>();
        for (WebPage page : topPages) {
            if (page == null) {
                continue;
            }
            final String content;
            try {
                content = TextScripts.normalize(page.getContent());
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (content == null || content.isBlank()) {
                continue;
            }
            Map<String, Integer> grams = countChineseGrams(content, queryTerms, HAN_RUN);
            if (wholeWord != null) {
                Matcher words = wholeWord.matcher(content);
                while (words.find()) {
                    if (isUsableChineseGram(words.group(), queryTerms)) {
                        grams.merge(words.group(), 1, Integer::sum);
                    }
                }
            }
            if (grams.isEmpty()) {
                continue;
            }
            documents.add(grams);
            for (Map.Entry<String, Integer> entry : grams.entrySet()) {
                documentFrequency.merge(entry.getKey(), 1, Integer::sum);
                totalFrequency.merge(entry.getKey(), entry.getValue(), Integer::sum);
            }
        }
        if (documents.isEmpty()) {
            return List.of();
        }

        int documentCount = documents.size();
        int minPages = Math.min(MIN_PAGES_FOR_CHINESE_TERM, documentCount);
        Map<String, Double> totalScores = new HashMap<>();
        for (Map<String, Integer> document : documents) {
            for (Map.Entry<String, Integer> entry : document.entrySet()) {
                int docFrequency = documentFrequency.get(entry.getKey());
                if (docFrequency < minPages) {
                    continue;
                }
                double tf = 1.0 + Math.log(entry.getValue());
                double idf = Math.log((documentCount + 1.0) / (docFrequency + 1.0)) + 1.0;
                totalScores.merge(entry.getKey(), tf * idf, Double::sum);
            }
        }

        List<Map.Entry<String, Double>> ranked = new ArrayList<>(totalScores.entrySet());
        ranked.sort(
                Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue)
                        .reversed()
                        .thenComparing(Map.Entry::getKey));
        if (ranked.size() > 60) {
            ranked = ranked.subList(0, 60);
        }

        List<Keyword> result = new ArrayList<>();
        double maxScore = ranked.isEmpty() ? 1.0 : ranked.get(0).getValue();
        for (Map.Entry<String, Double> candidate : ranked) {
            if (result.size() == MAX_DERIVED_KEYWORDS) {
                break;
            }
            String gram = candidate.getKey();
            if (isPartOfALongerTerm(gram, ranked, totalFrequency) || overlapsChosen(gram, result)) {
                continue;
            }
            double weight = MAX_DERIVED_WEIGHT * candidate.getValue() / maxScore;
            result.add(new Keyword(gram, Math.max(0.000001, Math.min(MAX_DERIVED_WEIGHT, weight))));
        }
        return result;
    }

    Map<String, Integer> countChineseGrams(String text, List<String> queryTerms, Pattern runPattern) {
        Map<String, Integer> counts = new HashMap<>();
        Matcher runs = runPattern.matcher(text);
        while (runs.find()) {
            // 用 code point 切,罕用漢字(𠀋 這類兩個 char 的字)才不會被切成一半
            int[] run = runs.group().codePoints().toArray();
            for (int size = MIN_GRAM; size <= MAX_GRAM; size++) {
                for (int start = 0; start + size <= run.length; start++) {
                    String gram = new String(run, start, size);
                    if (isUsableChineseGram(gram, queryTerms)) {
                        counts.merge(gram, 1, Integer::sum);
                    }
                }
            }
        }
        return counts;
    }

    private boolean isUsableChineseGram(String gram, List<String> queryTerms) {
        for (int i = 0; i < gram.length(); i++) {
            if (HAN_FUNCTION_CHARACTERS.indexOf(gram.charAt(i)) >= 0) {
                return false;
            }
        }
        for (String queryTerm : queryTerms) {
            if (gram.contains(queryTerm) || queryTerm.contains(gram)) {
                return false;
            }
        }
        for (String stopword : chineseStopwords) {
            if (gram.contains(stopword)) {
                return false;
            }
        }
        return true;
    }

    /** ねこ → ネコ. Hiragana and katakana are the same sounds, 0x60 code points apart. */
    static String hiraganaToKatakana(String text) {
        StringBuilder converted = new StringBuilder(text.length());
        text.codePoints().forEach(c -> converted.appendCodePoint(c >= 0x3041 && c <= 0x3096 ? c + 0x60 : c));
        return converted.toString();
    }

    /** 好朋 is dropped when 好朋友 is also a candidate and appears nearly as often. */
    private static boolean isPartOfALongerTerm(
            String gram, List<Map.Entry<String, Double>> ranked, Map<String, Integer> totalFrequency) {
        int frequency = totalFrequency.getOrDefault(gram, 0);
        for (Map.Entry<String, Double> other : ranked) {
            String longer = other.getKey();
            if (longer.length() > gram.length() && longer.contains(gram)
                    && totalFrequency.getOrDefault(longer, 0) >= 0.7 * frequency) {
                return true;
            }
        }
        return false;
    }

    private static boolean overlapsChosen(String gram, List<Keyword> chosen) {
        for (Keyword keyword : chosen) {
            if (gram.contains(keyword.getName()) || keyword.getName().contains(gram)) {
                return true;
            }
        }
        return false;
    }

    /** The words in a URL's host name: "https://www.elle.com/tw/x" -> [www, elle, com]. */
    static Set<String> hostWords(String url) {
        Set<String> words = new HashSet<>();
        if (url == null) {
            return words;
        }
        try {
            String host = java.net.URI.create(url).getHost();
            if (host != null) {
                Matcher matcher = ENGLISH_WORD.matcher(host.toLowerCase(Locale.ROOT));
                while (matcher.find()) {
                    words.add(matcher.group());
                }
            }
        } catch (IllegalArgumentException e) {
            // Not a valid URL: nothing to exclude.
        }
        return words;
    }

    /** Korean particles that attach to the end of a noun: 집사는, 집사가, 집사를 → 집사. */
    private static final List<String> KOREAN_PARTICLES = List.of(
            "에서", "에게", "한테", "으로", "처럼", "까지", "부터", "보다",
            "은", "는", "가", "을", "를", "의", "에", "와", "과", "도", "로", "만");
    /** Russian endings are at most this long: кот → кота, коту, котом, котами. */
    private static final int MAX_RUSSIAN_ENDING = 3;

    private Map<String, Integer> countTerms(
            String text, Set<String> excludedTerms, List<String> queryTerms) {
        Map<String, Integer> counts = new HashMap<>();
        Matcher matcher = WORD.matcher(text.toLowerCase(Locale.ROOT));

        while (matcher.find()) {
            String term = matcher.group();
            boolean hangul = HANGUL_CHARACTER.matcher(term).find();
            if (hangul) {
                if (containsAny(term, queryTerms) || excludedTerms.contains(term)) {
                    // 韓文的助詞直接接在名詞後面:搜 고양이 時,고양이가、고양이를 都是搜尋字本身
                    continue;
                }
                term = stripKoreanParticle(term);
            } else if (isInflectedQuery(term, queryTerms)) {
                continue;
            }
            // 韓文一個字就是一個音節,兩個字的詞很常見(집사、영화)
            int minLength = hangul ? 2 : MIN_TERM_LENGTH;
            if (term.length() < minLength || excludedTerms.contains(term)) {
                continue;
            }
            counts.merge(term, 1, Integer::sum);
        }
        return counts;
    }

    /** 집사는 → 집사. The noun must keep at least two syllables (정도 is not 정 + 도). */
    static String stripKoreanParticle(String term) {
        for (String particle : KOREAN_PARTICLES) {
            if (term.endsWith(particle) && term.length() - particle.length() >= 2) {
                return term.substring(0, term.length() - particle.length());
            }
        }
        return term;
    }

    /** кота, котом are the query кот with a case ending. Only for Cyrillic; English uses plural forms. */
    private static boolean isInflectedQuery(String term, List<String> queryTerms) {
        if (!Character.UnicodeScript.of(term.codePointAt(0)).equals(Character.UnicodeScript.CYRILLIC)) {
            return false;
        }
        for (String queryTerm : queryTerms) {
            if (term.startsWith(queryTerm) && term.length() - queryTerm.length() <= MAX_RUSSIAN_ENDING) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String term, List<String> parts) {
        for (String part : parts) {
            if (term.contains(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A query word together with its simple singular and plural forms, so that searching
     * "animals" does not come back with "animal" as a new keyword (or "cat" with "cats").
     */
    static Set<String> singularAndPluralForms(String word) {
        Set<String> forms = new HashSet<>();
        forms.add(word);
        forms.add(word + "s");
        forms.add(word + "es");
        if (word.endsWith("y") && word.length() > 1) {
            forms.add(word.substring(0, word.length() - 1) + "ies");
        }
        if (word.endsWith("ies") && word.length() > 3) {
            forms.add(word.substring(0, word.length() - 3) + "y");
        }
        if (word.endsWith("es") && word.length() > 2) {
            forms.add(word.substring(0, word.length() - 2));
        }
        if (word.endsWith("s") && word.length() > 1) {
            forms.add(word.substring(0, word.length() - 1));
        }
        return forms;
    }

    private Set<String> tokenizeToSet(String text) {
        Set<String> tokens = new HashSet<>();
        if (text == null || text.isBlank()) {
            return tokens;
        }

        Matcher matcher = WORD.matcher(TextScripts.normalize(text).toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private Set<String> loadStopwords() {
        Set<String> words = new LinkedHashSet<>();

        try (InputStream input = KeywordExpander.class.getResourceAsStream("/stopwords.txt")) {
            if (input != null) {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(input, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String word = line.trim().toLowerCase(Locale.ROOT);
                        if (!word.isEmpty() && !word.startsWith("#")) {
                            words.add(word);
                        }
                    }
                }
            }
        } catch (IOException e) {
            // Keep the built-in fallback terms below if the resource cannot be read.
        }

        // Fallback/common terms also protect tests or unusual launches without resources.
        words.addAll(Set.of(
                "a", "an", "and", "are", "as", "at", "be", "been", "being", "but",
                "by", "can", "could", "did", "do", "does", "doing", "down", "during",
                "for", "from", "had", "has", "have", "he", "her", "here", "hers", "him",
                "his", "how", "i", "if", "in", "into", "is", "it", "its", "just", "me",
                "more", "most", "my", "no", "not", "of", "off", "on", "once", "only",
                "or", "other", "our", "out", "over", "she", "should", "so", "some", "such",
                "than", "that", "the", "their", "them", "then", "there", "these", "they",
                "this", "those", "through", "to", "too", "under", "until", "up", "very",
                "was", "we", "were", "what", "when", "where", "which", "while", "who",
                "why", "will", "with", "would", "you", "your", "about", "after", "also",
                "before", "between", "movie", "movies", "film", "films", "review",
                "reviews", "website", "webpage", "page", "http", "https", "www", "com", "like", "member", "members", "one"));

        return words;
    }
}
