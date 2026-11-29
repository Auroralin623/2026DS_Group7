package edu.nccu.moviefinder.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import edu.nccu.moviefinder.model.SearchResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecentSearchesTest {

    @Test
    void theSameQueryGetsTheSameResultsWhateverItsCase() {
        RecentSearches recent = new RecentSearches();
        ArrayList<SearchResult> results = new ArrayList<>();

        recent.put("Cat", results, List.of("chef"), 1000);

        assertSame(results, recent.get(" cat ", 2000).results());
        assertEquals(List.of("chef"), recent.get("CAT", 2000).relatedKeywords());
        assertNull(recent.get("dog", 2000));
    }

    @Test
    void resultsAreForgottenAfterAWhile() {
        RecentSearches recent = new RecentSearches();
        recent.put("cat", new ArrayList<>(), List.of(), 1000);

        assertNotNull(recent.get("cat", 1000 + RecentSearches.KEEP_MS - 1));
        assertNull(recent.get("cat", 1000 + RecentSearches.KEEP_MS));
    }

    @Test
    void onlyTheLatestFewQueriesAreKept() {
        RecentSearches recent = new RecentSearches();
        for (int i = 0; i <= RecentSearches.MAX_ENTRIES; i++) {
            recent.put("q" + i, new ArrayList<>(), List.of(), 1000);
        }

        assertNull(recent.get("q0", 1000));
        assertNotNull(recent.get("q" + RecentSearches.MAX_ENTRIES, 1000));
    }
}
