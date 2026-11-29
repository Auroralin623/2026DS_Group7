package edu.nccu.moviefinder.controller;

import edu.nccu.moviefinder.model.SearchResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 記住最近幾次搜尋的結果,讓結果頁、比較頁、切換語言看到的是同一份排名。
 *
 * 每次重新搜尋,第二輪用的新關鍵字會隨抓到的網頁而變,排名也跟著不同。
 * 沒有這個暫存時,同一個字在結果頁和比較頁會出現兩種排名。
 * 只留很少筆、很短的時間:結果裡帶著每個網頁的內文,留太多會佔記憶體。
 */
class RecentSearches {
    static final int MAX_ENTRIES = 5;
    static final long KEEP_MS = 10 * 60 * 1000L;

    record Found(ArrayList<SearchResult> results, List<String> relatedKeywords, long savedAt) {
    }

    private final LinkedHashMap<String, Found> entries = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Found> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    synchronized Found get(String q, long now) {
        Found found = entries.get(key(q));
        if (found == null) {
            return null;
        }
        if (now - found.savedAt() >= KEEP_MS) {
            entries.remove(key(q));
            return null;
        }
        return found;
    }

    synchronized Found put(String q, ArrayList<SearchResult> results, List<String> relatedKeywords, long now) {
        Found found = new Found(results, List.copyOf(relatedKeywords), now);
        entries.put(key(q), found);
        return found;
    }

    private static String key(String q) {
        return q.trim().toLowerCase(Locale.ROOT);
    }
}
