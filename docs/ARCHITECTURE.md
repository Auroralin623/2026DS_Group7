# Architecture and Implementation Notes

This document describes the current MovieFinder implementation. The original proposal and development history are preserved separately in `docs/TEAM_PLAN.md` and the Git history. When implementation details differ from the original proposal, this document describes the current behavior.

## 1. Search Flow

```text
index.html
   |
SearchController
   |
SearchService.search(query)
   |
   +-- validate and normalize query
   +-- KeywordList.defaultsFor(query)             original scoring keywords
   +-- KeywordExpander.expand(query)              up to 3 localized movie-context queries
   |
   +-- Round 1: Tavily retrieval
   |      |
   |      +-- GoogleQuery.query(String)           legacy class name; calls Tavily
   |      +-- URL normalization and deduplication
   |      +-- SubLinkCrawler / PagePrefetcher      website tree construction and fetching
   |      +-- WordCounter                         keyword matching
   |      +-- WebTree post-order scoring
   |      +-- Ranker.sort                          QuickSort
   |
   +-- KeywordExpander.deriveKeywords(top roots)   TF-IDF related terms, max 3
   |
   +-- If new related terms exist:
   |      Round 2: Tavily retrieval with original query + derived terms
   |      Merge and deduplicate both rounds
   |      Re-score and sort using the original scoring keyword list
   |
   +-- apply result filtering
   +-- optional AiReranker (Cohere Rerank, top 15)
   +-- Top Match identification (TMDB integration is optional)
   |
   +-- result.html / compare.html
          +-- Related Keywords (when available)
          +-- keyword score and score breakdown
          +-- optional AI relevance score and original keyword rank
```

The second round is conditional. It is not an unconditional second API call sequence. The derived keywords expand retrieval queries only; they are not added to the scoring keyword list. This separation helps reduce topic drift from actor names, character names, or individual film titles discovered on the first-round pages.

### Tavily adapter naming

The class `GoogleQuery` retains a legacy name from the proposal-era design. Its current implementation calls the Tavily Search API. The name does not indicate that Google Search is used. The adapter preserves Tavily result order for comparison and merging logic.

## 2. Retrieval, Crawling, and Caching

- `KeywordExpander.expand()` creates up to three movie-context query variants in the query's language. For supported languages, the movie-related terms are localized; for other languages, at least one query preserves the original wording.
- A search round can return multiple candidate sites. Candidate URLs are normalized before deduplication so fragments and common tracking parameters do not create duplicate entries.
- `SubLinkCrawler` prioritizes links in the main article/content area and excludes navigation-like areas and unsuitable URLs such as non-HTML assets, login/policy/pagination pages, and generic search/tag pages where applicable.
- Website tree construction and page prefetching use parallel workers. The current implementation uses 12-thread pools and an approximately 8-second waiting limit for the relevant parallel stages. A slow subpage should not cause the entire search to fail; a root-only tree can be retained.
- The crawler is bounded to a root page and at most five selected subpages per website.
- Page content is cached to avoid repeatedly downloading the same URL during one search workflow. Failed URL requests are temporarily remembered to avoid immediate repeated failures. Tavily query results are also cached by the adapter.
- Jsoup parses static HTML and does not execute client-side JavaScript. When the extracted page text is unavailable or shorter than the configured threshold, the system can fall back to the Tavily-provided snippet. A snippet contains less information than a fully extracted page and may affect scoring.

Tavily plan quotas and API credit costs can change. Do not treat the number of query variants as a fixed number of API credits: the second round is conditional, and cached results may avoid an external request. Refer to Tavily's current dashboard and pricing documentation for live quota details.

## 3. Keyword Matching and Scoring

### 3.1 Page score

For a page `p`, its keyword score is calculated with logarithmic frequency weighting:

```text
PageScore(p) = Σ [ W(k) × log2(1 + Count(k, p)) ]
```

where:

- `k` is a scoring keyword;
- `W(k)` is the keyword weight;
- `Count(k, p)` is the number of valid occurrences of the keyword in the page text.

The logarithm reduces the effect of repeated occurrences. For example, a long tag or navigation page should not dominate a more useful article merely because it repeats the same keyword many times.

The matching implementation uses whole-word boundaries for space-separated terms and supports Chinese text, where word boundaries cannot be inferred from spaces in the same way. Matching is performed against extracted page text rather than counting occurrences inside raw HTML tags.

### 3.2 Website tree score

The score of each node is calculated in post-order:

```text
NodeScore(node) = PageScore(node)
                + 0.5 × Σ min(NodeScore(child), PageScore(node))
```

Each child contribution is discounted by `0.5` and capped at the parent page's own score. The cap prevents a large collection of child pages from overwhelming a weak root page.

The website score is:

```text
WebsiteScore(tree) = NodeScore(root) × TitleFactor(root)
```

`TitleFactor` is `3` when the root title contains configured film-related terms (for example, movie, film, movie review, or documentary terms); otherwise it is `1`.

### 3.3 Score breakdown

The displayed keyword breakdown must sum to the displayed website score. It therefore reflects:

1. logarithmic keyword contributions;
2. each descendant's depth discount;
3. the child-score cap, applied proportionally to the affected child breakdown; and
4. the root title factor.

Do not calculate the title factor a second time in the presentation layer. It is already included in the website score and its breakdown.

### 3.4 Filtering

After the two-round results are merged and ranked, the service applies the current filtering stages, including:

- `keepTreesMentioning`: retain trees containing relevant scoring terms;
- `dropRepeatedTitlesOnSameSite`: remove repeated titles from the same site;
- `dropSameArticleOnSiblingSites`: remove duplicated articles surfaced by sibling sites;
- `dropOtherKindsOfWork`: remove results that appear to concern another medium, such as a stage play, song, or novel;
- `keepTreesAboutFilms`: retain trees meeting the film-related content criterion; and
- `dropUnscoredTrees`: remove trees with no usable score.

The filtering sequence is part of the final ranking pipeline; a page retrieved by Tavily is not automatically guaranteed to appear in the final results.

## 4. TF-IDF Related-Term Discovery

After the first round, `KeywordExpander.deriveKeywords()` examines the root pages of up to five top-ranked websites and discovers up to three related terms using TF-IDF.

For a term `t` in document `d`:

```text
TF(t,d)  = 1 + ln(f(t,d))
IDF(t)   = ln[(N + 1) / (DF(t) + 1)] + 1
TF-IDF(t,d) = TF(t,d) × IDF(t)
```

where:

- `f(t,d)` is the frequency of term `t` in document `d`;
- `N` is the number of usable retrieved documents; and
- `DF(t)` is the number of documents containing term `t`.

Stopwords, original query terms, and terms derived from website host names are excluded. The implementation also applies language-specific candidate rules. For Chinese, it evaluates two-to-four-character candidates and requires a candidate to occur on at least two pages; it does not rely on a full Chinese word-segmentation dictionary.

The derived terms are used to form second-round search queries, not as additional scoring keywords. If no new terms are found, the second round is skipped. The frontend displays the discovered terms in the Related Keywords area when terms are available.

TF-IDF measures term frequency and document distribution; it is not a full semantic-understanding model. A term can be statistically prominent on retrieved pages without being conceptually close to the user's original intent. Topic drift remains a limitation.

## 5. AI Reranking (Cohere Rerank)

Cohere reranking is an optional internal stage of MovieFinder. It is distinct from the external ChatGPT, Claude, and Gemini search comparison in the evaluation dataset.

When `COHERE_API_KEY` is configured, `AiReranker` sends up to the top 15 keyword-ranked candidates to the Cohere Rerank API. The current code uses the model identifier `rerank-v5.0-fast`. Each candidate document includes its title, URL, Tavily summary, and extracted page text (truncated to the configured maximum of approximately 800 characters). The reranking query is framed as a movie-related search intent rather than simply passing the raw topic word.

The reranker returns relevance scores and a new order for the submitted candidates. The original keyword score and keyword rank are retained and displayed separately; AI reranking does not rewrite the keyword score breakdown. Candidates outside the submitted top-15 set retain their keyword-based relative order after the reranked group.

If `COHERE_API_KEY` is absent, or the Cohere request fails, the service falls back to the keyword-based ranking so the search can still return results. Whether the deployed instance actually has the key configured depends on the deployment environment and must not be assumed from the source code alone.

Cohere's models, trial limits, pricing, and rate limits can change. Check the current Cohere dashboard rather than relying on a fixed quota figure in project documentation.

## 6. Top Match Card (Optional TMDB Integration)

The system attempts to identify a specific movie when the leading results satisfy the configured title-prefix matching rules. This is stricter than merely checking whether a result title contains the query; generic lists such as “Movies about Friendship” should not automatically be treated as a single movie match.

When `TMDB_API_KEY` is configured:

1. The service derives a candidate movie title from the leading result and/or query.
2. It searches TMDB, preferring an exact title match before accepting a less strict match under the implementation's rules.
3. It retrieves the movie poster and Taiwan (`TW`) watch-provider data when available.
4. The card links to the TMDB watch-provider page when regional providers are available.

If TMDB is not configured, the movie cannot be identified, or the request fails, the card falls back to the leading result's Open Graph image when available and a YouTube search link. A generic movie icon is used when no usable image exists. Regional streaming availability may be incomplete.

The About page must retain the TMDB attribution required by the service: “This product uses the TMDB API but is not endorsed or certified by TMDB.”

## 7. Important Implementation Contracts

1. **Per-request keyword state:** `SearchService` is a Spring singleton. The `KeywordList` for a search must remain local to that search rather than being stored in a mutable shared field.
2. **Failure isolation:** one failed subpage should not fail the whole search. A failed site may be skipped or retained with limited content according to the service's fallback logic. A search-provider-level failure may raise `SearchUnavailableException`.
3. **Breakdown consistency:** the displayed keyword breakdown must add up to the displayed score, including child caps and the title factor.
4. **Search result order:** preserve provider order where comparison logic depends on original Tavily ranking; use insertion-order-preserving collections when merging.
5. **Keyword weights:** user-supplied terms must retain the highest scoring priority; derived terms must not be added to the scoring keyword list.
6. **Sorting:** `Ranker` implements the project's QuickSort requirement rather than replacing it with a library sort.
7. **Testability:** page creation and external service access should remain replaceable in tests so tests do not require live web requests.

## 8. Evaluation and Known Limitations

The evaluation uses Precision@5 to measure the proportion of relevant results among the first five results. The current MovieFinder-versus-Tavily comparison contains eight fixed English queries and two additional Chinese cases. The reported averages must distinguish the eight-query primary set from the ten-query combined set.

The LLM comparison uses ChatGPT, Claude, and Gemini over the eight fixed English queries. Its candidate list and strict review records are stored in `eval/llm_results.csv` and `eval/relevance_result/url_relevance_strict_review.csv` after those files are merged into the main branch.

The current judgments were completed by one evaluator. Some URLs could not be fully opened because of access restrictions, SSL/DNS failures, or redirects. Where applicable, the review record identifies whether the judgment was based on the page body, the search-index title/summary/list content, or the redirected destination, together with a confidence rating. This is not equivalent to two independent raters or third-party adjudication.

Other known limitations include:

- **Retrieval coverage:** MovieFinder can only rank pages retrieved by Tavily. Reranking cannot recover a relevant page that was never retrieved.
- **TF-IDF topic drift:** prominent terms on the top pages can be names or film-specific vocabulary rather than broader related concepts.
- **Chinese term extraction:** dictionary-free two-to-four-character candidates can include fragments or proper names.
- **Static HTML extraction:** Jsoup does not execute JavaScript, and snippet fallback provides less information than the full page.
- **Finite crawl budget:** limiting crawl depth and the number of child pages keeps latency practical but can miss deeper content.
- **External services:** Tavily, Cohere, and TMDB availability, quotas, response times, and data coverage may affect results.
- **Evaluation scope:** the current evaluation does not isolate the effect of TF-IDF expansion with a controlled on/off experiment. It therefore cannot attribute a measured Precision@5 difference specifically to query expansion.
- **Single-rater judgments:** relevance labels may include evaluator subjectivity.
- **Ambiguous queries:** short terms such as “AI”, person names, and place names can have multiple interpretations.

## 9. Proposal-to-Implementation Notes

| Area | Current implementation |
|---|---|
| Search provider | Tavily Search API; `GoogleQuery` remains a legacy class name |
| Query expansion | Language-aware movie-context expansion plus conditional TF-IDF related-term discovery |
| Search rounds | At most two; the second round runs only when new related terms are found |
| Scoring | Logarithmic keyword count, post-order website-tree score, child contribution cap, root-title factor |
| Matching | Whole-word matching for space-separated terms with Chinese text support |
| Sorting | Project QuickSort implementation |
| Reranking | Optional Cohere Rerank over the top 15 keyword-ranked candidates, with keyword fallback |
| Movie card | Optional TMDB poster and regional watch-provider integration |
| Evaluation | Precision@5; eight English core queries plus two supplementary Chinese cases for the Tavily comparison; external LLM comparison across the eight English queries |
