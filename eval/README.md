# Evaluation Data and Method

This folder contains the datasets used to evaluate MovieFinder's ranking quality. The evaluation distinguishes the MovieFinder-versus-Tavily comparison from the external LLM comparison because they use different source sets and test coverage.

## Files

| File | Purpose | Coverage |
|---|---|---|
| `queries.csv` | Fixed primary test queries | 8 English queries: `cat`, `food`, `cooking`, `friendship`, `family`, `romance`, `thriller`, `AI` |
| `judgments.csv` | Human relevance labels for MovieFinder and Tavily results | 10 queries: the 8 English queries plus 2 supplementary Chinese cases (`郁方`, `馬里亞納海溝`) |
| `llm_results.csv` | Collected top-five results from external LLM search tools | 8 English queries × 3 tools × 5 results = 120 rows |
| `relevance_result/url_relevance_strict_review.csv` | URL review record for the external LLM candidates | Includes URL access status, final URL, relevance judgment, reasoning, evidence basis, and confidence |

`llm_results.csv` and `relevance_result/url_relevance_strict_review.csv` were added on the `feature/d-keyword-quality-2026-11-22` branch. Merge that branch into `main` to make these files available in the main-branch version of this folder.

## Relevance Criteria

A result is labeled relevant (`1`) when it can help a user discover movies related to the query theme. A result is labeled irrelevant (`0`) when it does not meaningfully support that movie-discovery intent.

This is a task-specific criterion. In particular, a Tavily score of zero in this experiment means that none of the first five Tavily results for the evaluated queries met this project's movie-theme relevance criterion. It does not mean that Tavily is generally unable to find relevant information for ordinary web searches.

## Precision@5

```text
Precision@5 = Number of relevant results in the top five / 5
```

The average Precision@5 is calculated across the queries included in each evaluation set. Do not combine the two query sets without identifying which average is being reported:

- **Primary set:** 8 fixed English queries.
- **Supplementary set:** 2 Chinese cases added to examine additional multilingual/person-name/place-name behavior.
- **Combined set:** all 10 queries.

The report's MovieFinder-versus-Tavily results should retain the set distinction: MovieFinder's reported average is `0.925` on the eight fixed English queries and `0.78` on all ten queries; Tavily's reported average is `0.00` under the same relevance labels.

## External LLM Comparison

The external comparison includes ChatGPT, Claude, and Gemini. For each of the eight fixed English queries, the first five collected results from each tool are recorded in `llm_results.csv`, for 120 rows in total.

These tools are external comparison sources. They are not the same as Cohere Rerank, which is an optional component inside MovieFinder's own search pipeline. Cohere is not one of the three external LLM sources in this dataset.

The evaluation should record the prompt, tool/model information, and collection date where available. Search results can change over time, so this dataset is a record of the collected run rather than a guarantee that the same result order will recur.

## URL Review and Evidence

The strict-review CSV records more than whether an HTTP request succeeded. It includes:

- whether the URL could be opened;
- HTTP status and final URL when available;
- the binary relevance label;
- a short reason for the relevance decision;
- the evidence basis; and
- a confidence rating.

A URL that cannot be opened directly is not automatically labeled irrelevant. In such cases, a judgment may be based on the indexed page title, search snippet, list/category description, or the final redirected destination. The review record should state which evidence was used. This makes the decision auditable while distinguishing direct page inspection from indirect evidence.

## Rater and Methodological Limitations

The current relevance labels were completed by a single evaluator (`rater = A` in `judgments.csv`). The dataset does **not** represent two independent raters, and there was no third-person adjudication process. The earlier planning description of a two-rater procedure should not be treated as the method actually used.

Other limitations:

- The query set is small and intentionally theme-focused.
- Short or ambiguous queries such as `AI`, person names, and place names can have multiple plausible interpretations.
- Some candidate pages may be blocked, redirected, or unavailable during review.
- The relevance judgment is based on whether the page helps discover movies related to the theme, not on general website quality.
- The current evaluation does not include a controlled experiment with TF-IDF keyword expansion enabled versus disabled. Therefore, the results do not isolate the causal effect of query expansion on Precision@5.
- External LLM results are collected from separate tools and may not have identical retrieval capabilities or repeatability.

## CSV Schemas

`judgments.csv`:

```text
query,source,rank,url,rater,relevant
```

For the current Tavily-versus-MovieFinder dataset, `source` values are `tavily` and `moviefinder`.

`llm_results.csv`:

```text
query,source,rank,title,url
```

Current external source values are `chatgpt`, `claude`, and `gemini`.

`relevance_result/url_relevance_strict_review.csv` contains additional review fields, including `opens`, `status_code`, `final_url`, `notes`, `relevance_reason`, `review_basis`, and `review_confidence`.
