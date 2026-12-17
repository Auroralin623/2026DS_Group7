# 架構與介面約定

類別設計依照 proposal §3。本文件記錄實作時必須遵守的約定,以及和 proposal 不同的地方。

## 搜尋流程

```
index.html → SearchController → SearchService.search(q)
                                   │
                                   ├─ KeywordList.defaultsFor(q)   初始關鍵字
                                   ├─ KeywordExpander.expand(q)    "cat" → "cat movie"…
                                   │
                                   │  ┌── 最多 MAX_ROUND = 2 輪 ──────────────┐
                                   │  │ GoogleQuery.query()     取得候選網站  │
                                   │  │ SubLinkCrawler          最多 5 個子頁 │
                                   │  │ PagePrefetcher          先抓好網頁    │
                                   │  │ WebTree.setPostOrderScore 後序計分    │
                                   │  │ Ranker.sort             QuickSort     │
                                   │  │ KeywordExpander.deriveKeywords 新字詞 │
                                   │  └───────────────────────────────────────┘
                                   ├─ AiReranker(Cohere Rerank) 前 15 名重新排序,沒有金鑰時略過
                                   ▼
                        ArrayList<SearchResult> → result.html / compare.html
```

## 計分公式

```
WebPage.score    = Σ weight(k_i) × log2(1 + count(k_i))
WebNode.nodeScore = webPage.score + 0.5 × Σ min(child.nodeScore, webPage.score)
WebTree.totalScore = root.nodeScore × titleFactor
titleFactor       = 3,標題有電影、影評、紀錄片、film、movie 等字時;否則 1
```

- **次數效果遞減(log2):** 出現 1 次 = 1 × 權重,7 次 = 3 倍,63 次 = 6 倍。直接用次數 × 權重時,把同一個詞列出幾十次的標籤頁會遠遠領先(長度偏差)。
- **標題倍數:** 內文的電影用語常常只是網站選單,標題比較可靠。搜尋「攝護腺癌」時,原本第 6 名「紀錄片《慢慢來》入選電影節」是唯一和電影有關的結果。
- 「電影用語比例」的過濾(`keepTreesAboutFilms`)仍用次數 × 權重計算,門檻和以前相同。
- **搜尋頁、標籤頁不展開子網頁:** 網址有 `/search/`、`/tag/`、`/tags/` 或 `?q=` 這類參數,而且標題看不出和電影有關的網站(例如 `ctwant.com/search/攝護腺癌`),只計主頁。它的子網頁是其他關鍵字的搜尋頁,會重複出現同一個詞,加起來比主頁本身還多分。電影網站自己的標籤頁照常展開。任何網站的子網頁如果是搜尋頁、標籤頁,也不加進樹裡(例如一篇 Yahoo 新聞連到 `/tag/攝護腺癌`)。
- **JS 網頁:** Jsoup 讀到的內文少於 200 字或抓取失敗時,改用 Tavily 回傳的摘要(`content`,約 500 字)。不要用 `include_raw_content`:加了以後 Tavily 回傳的是另一批結果,「攝護腺癌 電影」的第 1 名《慢慢來》會消失。

## AI 重新排序(Cohere Rerank)

關鍵字計分只會數字出現幾次,分不出「醫療新聞提到某位導演」和「在談一部電影」。最後一步把關鍵字排名的前 15 名交給 Cohere 的重新排序模型(`rerank-v5.0-fast`,支援中文),依意思判斷相關度後重新排序。

- **一次搜尋只呼叫一次**,送出 15 個網站的標題、網址、Tavily 摘要和內文前 800 字。
- **送出的查詢不是使用者打的字**,而是「以「攝護腺癌」為主題的電影:電影介紹、影評、紀錄片或片單」。只送「攝護腺癌」時,模型會把最好的醫療新聞排在前面。
- **排序:** AI 相關度(0 到 1)高的在前,相同時依關鍵字名次;仍由 `Ranker` 的 QuickSort 排序。第 16 名以後照關鍵字名次接在後面。
- **分數不變:** 「分數」和分數明細仍是關鍵字分數,明細加總仍等於分數。AI 相關度和原本的關鍵字名次另外顯示在每筆結果的網址下方。
- **可以不用:** 沒有設定 `COHERE_API_KEY`、超過額度或連線失敗時,直接用關鍵字排名,搜尋不會失敗。
- **額度:** Cohere 試用金鑰免費,每分鐘 10 次、每月 1,000 次,每個人各自申請。相同查詢 10 分鐘內會重用結果,不會重複呼叫。
- **限制:** AI 只能重新排序 Tavily 給的候選網站;候選裡沒有的電影,它也找不回來。

## Top match 卡片(TMDB)

搜尋像是某一部電影的片名時(前 5 名中至少 2 筆標題以搜尋字詞開頭,而且第 1 名也是),第 1 名會放大成 Top match。標題開頭的《「『【這類符號不算,所以「《水餃皇后》影評」也算以「水餃皇后」開頭。英文影評開頭的「Review:」「Movie review -」「Film Review:」也會先去掉,所以「REVIEW: “Inception” (2010)」算以「Inception」開頭;後面一定要接冒號或破折號,「Review of the year」不會被去掉。只看「包含」不夠,因為「39 Movies about Friendship」這種片單也包含搜尋字詞。

`FilmFinder` 負責卡片上的海報和觀看連結:

1. **片名:** 第 1 名的標題裡有《片名》時用書名號裡的字,否則用搜尋字詞(去掉 movie、電影這類通用字)。
2. **TMDB:** 用 `/3/search/movie`(language=zh-TW)找片名完全相同的電影,沒有時才接受片名包含搜尋字詞的第一部。海報用 `w342` 尺寸。再用 `/3/movie/{id}/watch/providers` 查台灣(`TW`)的平台。
3. **連結:** 台灣有平台時連到 TMDB 的「在哪裡看」頁面,並列出平台名稱,註明資料來源是 JustWatch(TMDB 規定)。沒有平台時連到 YouTube 搜尋。
4. **查不到時:** 沒有 `TMDB_API_KEY`、TMDB 查不到或連線失敗,圖片改用第 1 名網頁的 `og:image`,連結改成 YouTube 搜尋。圖片也讀不到時,顯示原本的電影圖示。
5. 同一個片名和網址的結果會記住,重新整理頁面不會重新查詢。
6. TMDB 規定要在 About 頁放 TMDB 的 logo,並寫「This product uses the TMDB API but is not endorsed or certified by TMDB.」,不要拿掉。

## 必須遵守的約定

這些約定會影響其他人的模組。要修改時請先在群組討論。

1. **關鍵字清單是每次搜尋獨立的。** `SearchService` 是 Spring singleton,`KeywordList` 必須是區域變數,否則同時搜尋的使用者會互相污染。
2. **單一失敗不可擴大。** 子網頁失敗時該頁算 0 分,網站失敗時略過該網站,都不可讓整次搜尋失敗。只有搜尋引擎整個無法使用時(沒有金鑰、Tavily 連不上),`search` 才丟出 `SearchUnavailableException`,介面會顯示「搜尋服務暫時無法使用」。
3. **`breakdown` 加總必須等於 `score`。** 子網頁的貢獻要乘上折扣,深度為 d 的節點乘上 0.5^d。
4. **`GoogleQuery` 回傳的順序就是搜尋引擎的排名。** 比較頁依賴這個順序,所以要用 `LinkedHashMap`。
5. **使用者關鍵字的權重最高。** `keywords.csv` 和 `deriveKeywords` 的權重都必須低於 `KeywordList.USER_WEIGHT`。
6. **`Ranker` 必須自己實作 QuickSort。** 不可使用內建排序。
7. **`WebPage` 一律透過 `SearchService.newPage` 建立**,這樣測試才能不連網。

## 和 Proposal 不同的地方

| 項目 | Proposal | 實作 | 原因 |
|---|---|---|---|
| `SearchService.keywordList` | 欄位 | 區域變數 | singleton 的欄位會被同時搜尋的使用者共用 |
| `GoogleQuery` | 欄位 `query`,`query()` 無參數 | `query(String q)` | 成為 Spring bean 後不能保存單次查詢的狀態 |
| `GoogleQuery.query()` 回傳 | 標題 → 網址 | 網址 → 標題 | 不同網站可能同標題,以標題當 key 會遺失結果 |
| `GoogleQuery` 資料來源 | §2 寫 SerpApi,§3.3 圖寫 Jsoup | Tavily | Google 不再開放新用戶申請搜尋 API,課程 HW8 改用 Tavily。類別名稱沿用 proposal |
| `deriveKeywords` | `(topPages)` | `(topPages, originalQuery)` | 排除原始查詢並防止主題偏移時需要 |
| `buildTree` | `(url)` | `(url, title)` | 標題來自搜尋引擎的結果 |
| `runRound` | `(keywords)` | `(queries, kws)` | 查詢字串和計分關鍵字是兩回事 |
| `SearchService` | 無 | 增加 `googleResults(q)`、`newPage(...)` | 比較頁需要搜尋引擎的原始結果,測試需要替換網頁來源 |
| `WebPage`、`WebNode` | 無 | 增加 `fixture(...)` | 讓前端和 Ranker 不必等計分完成 |
| `WebPage` | 無 | 增加 `getContent()` | `deriveKeywords` 需要內文 |
| `MockSearchService`、`StageDemo` | 無 | 新增 | 支援平行開發,以及 Stage 1、2 的命令列展示 |
| `Hw8SearchService` | 無 | 曾新增,已刪除 | HW8 要顯示真實結果,當時完整流程還沒完成。完整流程可用後已刪除,HW8 版本保留在 `hw8` 標籤 |
| `SearchResult` | 欄位:rank、title、url、score、breakdown、tree | 新增可省略的 `snippet` 欄位 | 結果頁要顯示網頁摘要。原本 6 個參數的建構子照常可用,摘要為空字串時頁面不顯示 |
| `SearchService` | 無 | 新增 `relatedKeywords(q)`,目前回傳空清單 | 結果頁的 Related Keywords。由 C、D 接上 `deriveKeywords`,回傳空清單時頁面隱藏該區塊 |
| `PagePrefetcher` | 無 | 新增 | 平行抓取需要獨立的位置,否則 B 要改 A 和 C 的檔案 |

## 已知風險

### 關鍵字比對(Member B,W9 優先處理)

從 Stage 0 移植的 `countKeyword` 比對的是子字串,而且連 HTML 標籤都會計入。實測結果:

| 內容 | 關鍵字 | 目前結果 | 正確結果 |
|---|---|--:|--:|
| `category education cat` | `cat` | 3 | 1 |
| `email said AI main` | `AI` | 4 | 1 |

`cat` 和 `AI` 都是 proposal 的範例查詢,而且使用者關鍵字的權重最高,所以這個問題會直接影響排名。修正時要保留中文比對,因為中文沒有空格可以判斷單字邊界。

### 單次搜尋的抓取量(Member B、C,W12 前處理)

依 proposal 的上限估算,一次搜尋最多要抓:

```
10 個網站 × (1 根頁面 + 5 子頁面) × 2 輪 = 120 個網頁
```

依 `tavily.max-results=10` 計算。如果依序抓取,每頁 5 秒逾時,最差情況要 10 分鐘,使用者不可能等這麼久。處理方式:

- 在 `PagePrefetcher` 用執行緒池平行抓取。
- 快取已抓過的網頁,第二輪不重抓。
- 為整次搜尋設定時間上限,時間到就用已有的結果排名。
- 若仍太慢,第二輪只重抓新出現的網站,或減少每輪的網站數。

### Tavily 額度(Member E 在 HW8 時確認,之後由 Member C 管理)

依 HW8 說明,Tavily 免費方案每月 1,000 次查詢。每個擴充查詢都是一次呼叫,`expand` 產生 3 個查詢、跑 2 輪時,一次完整搜尋約 6 次,全組一個月大約只能做 160 次完整搜尋。開發時請:

- 快取相同查詢的結果。
- 平時用 mock profile 或 `tavily-sample.json` 開發。
- 每個人用自己的金鑰,不要共用,也不要 commit。

### 內文長度偏差(Member A,W12)

長網頁的關鍵字次數天生較多,proposal §5.4 也提到這點。已改用 log2(1 + 次數) 讓次數的效果遞減(見計分公式)。

### 動態載入的網頁(Member B)

Jsoup 不會執行 JavaScript,完全靠前端渲染的網站抓不到內文。這類網頁會以低分呈現,報告時可列為系統限制。

### AI 重新排序的穩定性(Member C)

Cohere 的模型會更新,同一組網站在不同時間的相關度可能略有不同。報告比較「有沒有 AI 重新排序」時,兩種排名要用同一次搜尋的結果(每筆結果都顯示原本的關鍵字名次)。
