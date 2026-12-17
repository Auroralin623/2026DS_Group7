package edu.nccu.moviefinder.controller;

import edu.nccu.moviefinder.model.SearchResult;
import edu.nccu.moviefinder.service.FilmFinder;
import edu.nccu.moviefinder.service.SearchService;
import edu.nccu.moviefinder.service.SearchUnavailableException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 只負責轉交請求和整理要顯示的資料,不處理商業邏輯。
 */
@Controller
public class SearchController {
    private static final Logger log = LoggerFactory.getLogger(SearchController.class);

    private final SearchService searchService;
    private final RecentSearches recent = new RecentSearches();

    /** Top match 的海報和觀看連結;沒有注入(測試)時卡片照舊只連到網頁。 */
    private FilmFinder filmFinder;

    public SearchController(SearchService searchService) {
        this.searchService = searchService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFilmFinder(FilmFinder filmFinder) {
        this.filmFinder = filmFinder;
    }

    @GetMapping("/")
    public String index(Model model) {
        model.addAttribute("active", "search");
        return "index";
    }

    @GetMapping("/about")
    public String about(Model model) {
        model.addAttribute("active", "about");
        return "about";
    }

    @GetMapping("/search")
    public String search(@RequestParam(defaultValue = "") String q, Model model, HttpServletResponse response) {
        q = ResultPresenter.cleanQuery(q);
        if (q.isBlank()) {
            return "redirect:/";
        }
        ArrayList<SearchResult> results = new ArrayList<>();
        List<String> related = List.of();
        try {
            RecentSearches.Found found = find(q);
            results = found.results();
            related = found.relatedKeywords();
        } catch (SearchUnavailableException e) {
            model.addAttribute("searchError", true);
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        }

        int featuredIndex = ResultPresenter.featuredIndex(q, results);
        boolean narrow = featuredIndex >= 0;
        SearchResult top = narrow ? results.get(featuredIndex) : null;
        model.addAttribute("q", q);
        model.addAttribute("active", "search");
        model.addAttribute("results", results);
        model.addAttribute("featured", top);
        model.addAttribute("film", narrow && filmFinder != null
                ? filmFinder.find(q, top.getTitle(), top.getUrl()) : null);
        model.addAttribute("featuredMatches", ResultPresenter.titleMatches(q, results));
        model.addAttribute("topN", Math.min(ResultPresenter.TOP_N, results.size()));
        model.addAttribute("sources", narrow ? ResultPresenter.relatedSources(results) : List.of());
        model.addAttribute("contributions",
                ResultPresenter.contributions(results.isEmpty() ? null : results.get(0)));
        model.addAttribute("details", ResultPresenter.details(results));
        model.addAttribute("visible", ResultPresenter.VISIBLE_RESULTS);
        model.addAttribute("relatedKeywords", results.isEmpty() ? List.of() : related);
        return "result";
    }

    @GetMapping("/compare")
    public String compare(@RequestParam(defaultValue = "") String q, Model model, HttpServletResponse response) {
        q = ResultPresenter.cleanQuery(q);
        model.addAttribute("active", "compare");
        if (q.isBlank()) {
            return "compare";
        }
        LinkedHashMap<String, String> tavily = new LinkedHashMap<>();
        try {
            tavily = searchService.googleResults(q);
        } catch (IOException | IllegalStateException e) {
            log.warn("Tavily search failed: {}", e.getMessage());
            model.addAttribute("googleError", true);
        }
        ArrayList<SearchResult> results = new ArrayList<>();
        try {
            results = find(q).results();
        } catch (SearchUnavailableException e) {
            model.addAttribute("resultsError", true);
        }
        if (model.containsAttribute("googleError") && model.containsAttribute("resultsError")) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        }
        model.addAttribute("q", q);
        model.addAttribute("google", tavily);
        model.addAttribute("tavilyRanks", ResultPresenter.ranks(tavily));
        model.addAttribute("results", results);
        model.addAttribute("visible", ResultPresenter.VISIBLE_RESULTS);
        return "compare";
    }

    /** 最近搜過同一個字就用同一份結果,否則搜尋一次並記下來。搜尋失敗或沒有結果時不記。 */
    private RecentSearches.Found find(String q) {
        long now = System.currentTimeMillis();
        RecentSearches.Found found = recent.get(q, now);
        if (found != null) {
            return found;
        }
        ArrayList<SearchResult> results = searchService.search(q);
        List<String> related = relatedKeywords(q);
        // 沒有結果時不記:可能只是剛好所有網頁都抓不到,下次再搜一次比較好
        if (results.isEmpty()) {
            return new RecentSearches.Found(results, related, now);
        }
        return recent.put(q, results, related, now);
    }

    private List<String> relatedKeywords(String q) {
        List<String> keywords = searchService.relatedKeywords(q);
        return keywords == null ? List.of() : keywords;
    }
}
