# MovieFinder

主題式電影搜尋引擎（2026 資料結構 Group 7）。輸入 `cat`、`cooking`、`friendship` 等主題後，系統會透過 Tavily Search API 擷取候選網站，讀取網站主頁與符合條件的子頁面，建立 Website Tree，依電影主題相關性計分並排序。

- 分工與開發時程：[docs/TEAM_PLAN.md](docs/TEAM_PLAN.md)
- 系統架構與實作約定：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- 成效評估資料與方法：[eval/README.md](eval/README.md)

## Quick Start

需要 JDK 17 以上版本。專案包含 Maven Wrapper，不必另外安裝 Maven。Windows PowerShell 請使用 `mvnw.cmd`；macOS/Linux 可使用 `./mvnw`。

```bash
# 執行測試
./mvnw test

# 使用 mock profile 啟動（使用測試資料，不需要外部 API key）
./mvnw spring-boot:run -Dspring-boot.run.profiles=mock
```

啟動後開啟 `http://localhost:8080`。`mock` profile 用於本機介面展示與測試，不代表真實搜尋流程。

## Run Real Search

真實搜尋需要設定 Tavily API key：

```bash
# macOS / Linux
export TAVILY_API_KEY=你的金鑰
./mvnw spring-boot:run
```

```powershell
# Windows PowerShell
$env:TAVILY_API_KEY="你的金鑰"
./mvnw.cmd spring-boot:run
```

請將 API key 設為本機或部署平台的環境變數，不要寫入原始碼、設定檔或 commit。Tavily 的免費額度與計價方式可能調整，請以官方 Dashboard 與 Pricing 文件為準。系統每輪使用最多三個語境化查詢；只有第一輪找到新的 related keywords 時才會執行第二輪，因此每次搜尋不保證固定呼叫相同次數。查詢快取也可能減少實際 API 呼叫。

## Optional Integrations

### Cohere AI Reranking

設定 `COHERE_API_KEY` 後，系統會將關鍵字排序前 15 筆候選網站送交 Cohere Rerank 重新排序。未設定金鑰或 API 呼叫失敗時，系統會保留原本的 keyword-based ranking，不會因此中止搜尋。

```bash
# macOS / Linux
export COHERE_API_KEY=你的金鑰
```

```powershell
# Windows PowerShell
$env:COHERE_API_KEY="你的金鑰"
```

目前程式使用的模型名稱、輸入欄位與 fallback 流程，請參閱 [AI Reranking](docs/ARCHITECTURE.md#ai-reranking-cohere-rerank)。Cohere 的方案、額度與模型可用性可能變動，請查閱 Cohere 官方 Dashboard，不要依賴文件中的舊額度數字。

### TMDB Top Match Card

設定 `TMDB_API_KEY` 後，Top Match 卡片可取得電影海報與台灣觀看平台資訊。若未設定金鑰、查無電影或 API 失敗，系統會使用候選網頁的分享圖片（若有），並提供 YouTube 搜尋連結作為替代。

```bash
# macOS / Linux
export TMDB_API_KEY=你的金鑰
```

```powershell
# Windows PowerShell
$env:TMDB_API_KEY="你的金鑰"
```

## Search Pipeline

1. 驗證並整理使用者輸入的 query。
2. `KeywordExpander` 依查詢語言加入電影語境，產生最多三個第一輪搜尋 query。
3. 透過 Tavily 擷取候選網站。`GoogleQuery` 是沿用早期設計的類別名稱，現在實際呼叫的是 Tavily Search API，不是 Google Search API。
4. 平行取得網站主頁與符合條件的子頁面，建立 Website Tree。
5. 使用關鍵字計數與 logarithmic scoring 計算頁面分數，並以 post-order traversal 計算網站樹分數。
6. 使用 QuickSort 排序第一輪結果，從排名較前網站的 root pages 以 TF-IDF 找出最多三個 related keywords。
7. 只有找到新的 related keywords 時才執行第二輪。Derived keywords 用於擴展搜尋 query，不加入原始 scoring keyword list。
8. 合併兩輪結果、依 normalized URL 去重、重新計分排序並套用結果篩選規則。
9. 若設定 `COHERE_API_KEY`，以 Cohere Rerank 重新排序前 15 筆候選結果；失敗時回退至 keyword ranking。
10. 進行 Top Match 識別（選用 TMDB 資料），顯示搜尋結果與 Related Keywords。

更多細節請見 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## Evaluation

目前評估資料分成兩組：

- `judgments.csv`：MovieFinder 與 Tavily 原始排名的比較，包含 8 個固定英文查詢，以及另外 2 個中文補充案例。
- `llm_results.csv`：ChatGPT、Claude、Gemini 在 8 個固定英文查詢中的前五筆結果；共 120 筆候選結果。`relevance_result/url_relevance_strict_review.csv` 記錄網址檢查狀態、判斷依據與信心程度。

Precision@5 的標註由單一評分者完成，並非雙人獨立評分或第三人仲裁。評估方法、檔案欄位與限制請見 [eval/README.md](eval/README.md)。

> 注意：截至本次文件整理，LLM 評估 CSV 位於 `feature/d-keyword-quality-2026-11-22` 分支；將該分支的評估檔案合併至 `main` 後，上述檔案連結才會在 main branch 生效。

## Development Notes

請依照 [docs/TEAM_PLAN.md](docs/TEAM_PLAN.md) 的分支與 Pull Request 流程開發。`TEAM_PLAN.md` 保留原始分工及開發時程，屬於歷史紀錄；系統最終流程與目前實作以 `docs/ARCHITECTURE.md` 為準。

## Security

- 不要將 `TAVILY_API_KEY`、`COHERE_API_KEY` 或 `TMDB_API_KEY` commit 到 GitHub。
- 若金鑰意外外流，請在對應服務 Dashboard 撤銷並重新建立。
- 部署環境的 API keys 應使用平台提供的 Environment Variables / Secrets 設定。
