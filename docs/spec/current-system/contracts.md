# Current-System Contracts

**Status:** Verified brownfield baseline

**Last verified:** 2026-10-01

This document owns browser routes, HTTP endpoints, compatibility boundaries,
response naming, and error/degradation shapes. Paths are current contracts, not a
roadmap. The Spring base URL is `http://localhost:8080/api/v1`; data-service paths
are internal unless explicitly consumed outside the backend.

## Compatibility Rules

- Do not rename an existing endpoint, request field, or response field unless all
  backend, frontend, data-service, tests, and documentation consumers migrate in
  the same change.
- Browser routes and HTTP API paths are separate namespaces.
- The frontend uses the Spring API for normal application flows. Spring may call
  FastAPI through `DATA_SERVICE_URL`.
- Missing optional provider evidence is represented by empty collections, nullable
  fields, partial sections, status metadata, or an unavailable response. It is not
  replaced with synthetic data.

## Frontend Browser Routes

| Route | Current behavior |
|---|---|
| `/` | Redirects to `/dashboard` |
| `/dashboard` | Dashboard home |
| `/charts` | Redirects to `/workspace` |
| `/workspace` | Chart workspace |
| `/workspace/:symbol` | Chart workspace scoped to a symbol |
| `/watchlist` | Watchlist and market grid |
| `/news` | News hub |
| `/news/:symbol` | Symbol-scoped news |
| `/reports` | Analysis/reports landing page |
| `/reports/:symbol` | Symbol-scoped reports |
| `/journal` | Trading journal |
| `/transactions` | Transaction ledger view |
| `/portfolio` | Portfolio management |
| `/portfolio/:portfolioId` | Selected portfolio |
| `/portfolios` | Redirects to `/portfolio` |
| unmatched route | Redirects to `/dashboard` |

`frontend/src/App.tsx` is the route authority.

## Backend API

Every path below is relative to `/api/v1`.

| Area | Method and path | Contract purpose |
|---|---|---|
| Assets | `GET /assets` | List tracked assets |
| Assets | `GET /assets/{symbol}` | Fetch a tracked asset |
| Assets | `POST /assets/batch` | Resolve and persist normalized symbols in batch |
| Assets | `POST /assets/batch-profiles` | Company profiles and logo URLs per symbol; each symbol degrades independently; 24-hour cache |
| Assets | `GET /assets/{symbol}/detail` | Company profile plus regular/pre-market/post-market quote sections, each with status/source/timestamp |
| Assets | `DELETE /assets/{symbol}` | Delete a tracked asset |
| Prices | `GET /prices/{symbol}/latest` | Latest real price through `lookupFreshLatest`. `PriceResponseDto` also carries the nullable `priceAsOf` (ISO instant, UTC: the candle time of the price used, the same value as `timestamp`) and `priceStatus` (`OK` provider-confirmed; `STALE` a stored price that a failed or empty refresh could not confirm). No price at all (`NONE_*` lookup) stays `404` and a dependency failure stays `503`. Only `OK` answers are cached in `latestPriceCache`. `GET /prices/{symbol}/history` and the batch history rows leave both fields `null`. Decision record `docs/product/decisions/2026-10-26-price-staleness.md`. |
| Prices | `GET /prices/{symbol}/history?interval=&range=` | DB-first historical OHLCV refresh |
| Prices | `POST /prices/batch-history` | Per-symbol historical results with isolated degradation |
| Prices | `POST /prices/batch-latest` | Normalized regular/extended-hours quotes with per-symbol degradation; 30-second cache |
| Market | `GET /market/sessions?exchanges=` | Exchange session state (`PRE_MARKET`, `REGULAR`, `POST_MARKET`, `CLOSED`, `UNKNOWN`) |
| Technical | `GET /technical/{symbol}?interval=&range=` | Technical indicators |
| Technical | `GET /technical/{symbol}/signals?interval=&range=` | Technical signal summary |
| Technical | `GET /technical/{symbol}/workspace` | Technical workspace proxy; 503 when unavailable |
| Technical | `POST /technical/{symbol}/copilot` | Technical copilot proxy; 503 when unavailable |
| Analysis | `GET /analysis/patterns/{symbol}` | Pattern detection proxy |
| Analysis | `POST /analysis/decision-support` | Decision-support proxy |
| Agent analysis | `GET /agent-analysis/{ticker}` | Cached or newly computed multi-agent result. `decision_status` is `{status, reason}` (`OK` or `FAILED`) or `null` when the data-service status is unknown; when `FAILED`, `decision` and `confidence` are `null` (the unparseable placeholder is withheld) and `portfolio_manager_reasoning` is still returned. Only `OK` results are cached; a cache entry without `decision_status` is ignored. See `docs/product/decisions/2026-10-26-agent-analysis-decision-status.md`. Fixtures: `agent-analysis.json`, `agent-analysis-failed.json` |
| Agent analysis | `DELETE /agent-analysis/{ticker}/cache` | Evict one ticker cache |
| Agent analysis | `DELETE /agent-analysis/cache` | Evict all agent-analysis cache entries |
| Analyst | `GET /analyst/{symbol}/recommendations` | Analyst recommendation trends |
| Analyst | `GET /analyst/{symbol}/price-target` | Analyst price target |
| Backtest | `GET /backtest/{symbol}` | Strategy backtest |
| Chat | `POST /chat/ask` | Chat/insight request |
| Reports | `GET /reports/company/{symbol}` | Company report |
| Reports | `GET /reports/smart/{symbol}` | Smart report; additive nullable `sectionStatus` (`overall`, `components` of `status` + `reason`) |
| Reports | `GET /reports/test` | Diagnostic report response |
| Fundamentals | `GET /fundamentals/{symbol}` | Fundamental series |
| Fundamentals | `GET /fundamentals/{symbol}/ratios` | Financial ratios |
| Fundamentals | `GET /fundamentals/{symbol}/earnings?periods=` | Earnings history |
| Fundamentals | `GET /fundamentals/{symbol}/insider` | Insider activity |
| Fundamentals | `GET /fundamentals/{symbol}/institutional` | Institutional ownership/scores |
| Fundamentals | `GET /fundamentals/{symbol}/history` | Multi-year annual financial history (`FinancialHistoryResponse`: `symbol`, `status` `AVAILABLE`/`PARTIAL`/`EMPTY`/`UNAVAILABLE`, `currency`, `periodType` fixed `annual`, `retrievedAt`, `points`); always HTTP 200, the business state is in `status`; `points` ascend by `fiscalYear`; each point has `fiscalYear`, `fiscalYearEnd` (ISO date string), `revenue`, `netIncome`, `operatingCashFlow`, `capitalExpenditure`, `freeCashFlow`, `totalAssets`, `totalLiabilities`, `totalEquity`, `totalDebt`, `cash`, `netDebt`, `debtToEquity`, `currentRatio`, `roe`, `roa`, `netMargin`, `fcfMargin`, `revenueGrowth`, `netIncomeGrowth` (all nullable numbers, `null` never `0`) and `notMeaningful` (array of ratio field names whose denominator was not positive; always present) |
| News | `GET /news?category=&page=&size=&symbols=` | Categorized news page |
| News | `GET /news/portfolio` | Portfolio-related news |
| News | `GET /news/macro` | Macro news |
| News | `GET /news/{symbol}` | Symbol news |
| Notifications | `GET /notifications` | List notifications |
| Notifications | `GET /notifications/unread` | List unread notifications |
| Notifications | `POST /notifications/read-all` | Mark all notifications read |
| Macro | `GET /macro/snapshot` | Macro snapshot; 503 when every field is unavailable |
| Calendar | `GET /calendar?symbols=` | Combined earnings/economic calendar |
| Calendar | `GET /calendar/earnings?symbols=` | Earnings calendar |
| Calendar | `GET /calendar/economic-events` | High-impact economic events |
| Legacy positions | `GET /portfolio/positions` | List position records |
| Legacy positions | `POST /portfolio/positions` | Create a position record |
| Legacy positions | `PUT /portfolio/positions/{id}` | Update a position record |
| Legacy positions | `DELETE /portfolio/positions/{id}` | Delete a position record |
| Dashboard | `GET /portfolio/summary` | Portfolio totals and PnL summary; price-derived fields are `null` and `pricingComplete=false` when any current price is unavailable. `pricingStatus` (nullable, appended last) is the worst price status among its positions (`FAILED` > `STALE` > `EMPTY` > `OK`), `null` when there are no positions; a `STALE` stored price is still a price, so it does not make `pricingComplete` false |
| Dashboard | `GET /portfolio/performance?period=&benchmark=` | Performance and optional benchmark series |
| Dashboard | `GET /portfolio/performance/comparison?portfolioIds=&benchmarks=&period=` | Multi-series cumulative return comparison; portfolio values use ledger quantities held on each price date, including positions later sold |
| Dashboard | `GET /portfolio/positions/performance?portfolioId=` | Position-level time-window performance; price-derived fields are `null` when the current price is unavailable. Each row carries the nullable `priceAsOf` (ISO instant, UTC: candle time of the current price, `null` without a price) and `priceStatus` (`OK`, `STALE` for a stored price after a failed or empty refresh, `FAILED`/`EMPTY` with no price; a lookup that throws counts as `FAILED`), appended last |
| Dashboard | `GET /portfolio/allocation` | Allocation slices; values and amounts are `null`, never cost-based, when real prices are incomplete. It reads the same lookup price as `positions/enriched` (a `STALE` stored price is used, as before) but its slice shape is unchanged and carries no price status |
| Dashboard | `GET /portfolio/positions/enriched` | Positions enriched with real current price/PnL; positions stay present with nullable price-derived fields when pricing is unavailable. Each position also carries the nullable `priceAsOf` and `priceStatus` (same meaning as on `positions/performance`), appended last. `GET /portfolio/performance` and `/performance/comparison` are history-only and unchanged |
| Analytics | `POST /portfolio/optimize` | Portfolio optimization proxy |
| Analytics | `POST /portfolio/rebalance-check` | Rebalance analysis proxy |
| Journal | `GET /journal/trades?page=&size=&sort=` | Paged persistent journal trades; `currentPrice`, `marketValue`, `pnl`, and `returnPct` remain `null` when current market evidence is unavailable. Each trade also carries the nullable `priceAsOf` (ISO instant, UTC: the time of the price candle used) and `priceStatus` (`OK`, `STALE`, `FAILED`, `EMPTY`). Open trades: `OK` is a provider-confirmed price; `STALE` is a stored price that no refresh could confirm (`priceAsOf` = its candle time), or, when no price is found at all, the persisted values kept unchanged (`priceAsOf` = the trade's `updatedAt`, approximate: the last row write); `FAILED`/`EMPTY` only when there is no price and no persisted price (`priceAsOf` null). Closed trades: both `null`. `POST`/`PUT` responses return the saved trade with both `null`. Known limit: `GET /journal/trades/stats` counts open trades of any `priceStatus` in its aggregates. Decision record `docs/product/decisions/2026-10-26-price-staleness.md`. |
| Journal | `GET /journal/trades/stats` | Journal statistics; return aggregates are `null` when no priced trade supports them |
| Journal | `POST /journal/trades` | Create a journal trade |
| Journal | `PUT /journal/trades/{id}` | Update a journal trade |
| Journal | `DELETE /journal/trades/{id}` | Delete a journal trade |
| Watchlists | `GET /watchlists` | List persistent watchlists |
| Watchlists | `GET /watchlists/{id}/research-snapshot?limit=&offset=&symbols=&refresh=` | Bounded, partially degradable research grid |
| Watchlists | `POST /watchlists` | Create a watchlist |
| Watchlists | `POST /watchlists/{id}/symbols` | Add a normalized symbol |
| Watchlists | `DELETE /watchlists/{id}/symbols/{symbol}` | Remove a symbol |
| Watchlists | `DELETE /watchlists/{id}` | Delete a watchlist |
| Portfolios | `GET /portfolios` | List transaction-ledger portfolios |
| Portfolios | `POST /portfolios` | Create a portfolio |
| Portfolios | `PUT /portfolios/{portfolioId}` | Update portfolio metadata |
| Portfolios | `DELETE /portfolios/{portfolioId}` | Delete an empty portfolio; active holdings conflict |
| Ledger | `GET /portfolios/{portfolioId}/transactions` | List portfolio transactions; each includes the additive `originLocator` (`manual:<UUID>` or `manual:legacy:<id>` for MANUAL, possibly `null` for CSV). The frontend transaction history shows the source and the returned locator, or states when the locator is absent. |
| Ledger | `POST /portfolios/{portfolioId}/transactions` | Add a manual ledger transaction. `source` is `MANUAL` or omitted (`MANUAL`); `source=CSV` returns `422` with the standard error body ("CSV transactions are created only through imports") because CSV events must carry a `csv:` identity that only the import route produces (R-20) |
| Ledger | `DELETE /portfolios/{portfolioId}/transactions/{transactionId}` | Void a ledger entry (the row is retained with `voided_at` set and excluded from every read; `404` once voided or unknown). The void is validated under the per-portfolio ledger lock: when the remaining active events no longer replay (for example voiding a BUY a later SELL depends on) it returns `409` with the standard error body naming the symbol and changes nothing. The linked transaction journal record is deleted in the same transaction as the void, so both happen or neither does |
| Ledger | `GET /portfolios/{portfolioId}/holdings` | Derive current holdings from transactions |
| Portfolio State | `POST /portfolios/{portfolioId}/states` | Body `{"asOf":"YYYY-MM-DD"}`. Derives the state from active events and stored prices, persists it and returns it: `201` when the version is new, `200` when it already existed. `400` for a missing or invalid `asOf` or one after today (UTC date); `404` for an unknown portfolio. |
| Portfolio State | `GET /portfolios/{portfolioId}/states/{version}` | Replays a stored state from its stored event ids (voided events included) and valuation inputs, checks the replayed version equals the stored one, and returns it. `404` for an unknown portfolio or version; `409` with the standard error body when the replay differs. Response fields (both routes): `version`, `portfolioId`, `asOf`, `exposureStatus`, `sourceEventIds`, `positions[]` (`symbol`, `assetType`, `quantity`, `averageCost`, `costBasis`, `realizedPnl`, `currency`, `valuationStatus`, `price`, `priceDate`, `marketValue`, `weight`) and `assetTypeWeights` (object, keys sorted, empty unless `exposureStatus` is `COMPLETE`). Absent values are JSON `null`, never zero. |
| CSV Import | `POST /portfolios/{portfolioId}/imports` | Body is the CSV file, `Content-Type: text/csv`. Stages it and returns the batch (`201`); nothing enters the ledger. `400` rejects the whole file (empty or no data rows, over 1,048,576 bytes or 5,000 data rows, missing/unknown/duplicate header, invalid UTF-8, unterminated quote); `404` for an unknown portfolio; `415` for another content type. |
| CSV Import | `GET /portfolios/{portfolioId}/imports/{batchId}` | Returns the staged or accepted batch; `404` for an unknown portfolio or batch. |
| CSV Import | `POST /portfolios/{portfolioId}/imports/{batchId}/accept` | Inserts the `VALID` rows as `source=CSV` events in trade-date then row-number order and returns the batch with final row statuses (`200`); accepting an accepted batch returns it unchanged. `404` for an unknown portfolio or batch. Response fields (all three routes): `batchId`, `portfolioId`, `status` (`STAGED`, `ACCEPTED`), `fileSha256`, `createdAt`, `acceptedAt` (`null` until accepted), `counts` (`valid`, `invalid`, `duplicate`, `accepted`, `rejected`) and `rows[]` (`rowNumber`, `status`, `message`, `originLocator`, `transactionId`). Row `status` is `VALID`, `INVALID`, `DUPLICATE` (locator already in the ledger, voided events included), `ACCEPTED` or `REJECTED` (refused by the ledger, for example a sell above the holding). Absent values are JSON `null`. |
| Portfolio analytics | `GET /portfolios/overview?market=&pinned=&riskLevel=&limit=&offset=` | Cards for the default user's portfolios plus an aggregate; see "Portfolio analytics (additive, 2026-10-30)". `market` is `ALL` (default), `BIST` or `US`; `riskLevel` is `LOW`, `MEDIUM` or `HIGH`; `limit` 1..200 (default 50); `offset` >= 0 (default 0). Invalid values answer `400`. Fixture `redesign-portfolio-overview.json` |
| Portfolio analytics | `PUT /portfolios/{portfolioId}/pin` | Body `{"pinned": true\|false}` (required, `400` when missing). Idempotent; returns `{portfolioId, pinned}`; `404` for an unknown portfolio. Fixture `redesign-portfolio-pin.json` |
| Portfolio analytics | `GET /portfolios/{portfolioId}/summary` | Value, day change, unrealized and realized-YTD P&L; `cash` always `null`. `404` for an unknown portfolio. Fixture `redesign-portfolio-summary.json` |
| Portfolio analytics | `GET /portfolios/{portfolioId}/allocation?by=` | Slices by `HOLDING` or `SECTOR`; `by` is required (`400` when missing or invalid). Fixture `redesign-portfolio-allocation.json` |
| Portfolio analytics | `GET /portfolios/{portfolioId}/gains` | Winners/losers count, net unrealized P&L and per-symbol P&L. Fixture `redesign-portfolio-gains.json` |
| Portfolio analytics | `GET /portfolios/{portfolioId}/monthly-returns?months=` | Time-weighted monthly returns; `months` 1..60 (default 12), else `400`. Fixture `redesign-portfolio-monthly-returns.json` |
| Portfolio analytics | `GET /portfolios/{portfolioId}/holdings/analysis?sort=` | Per-holding weight, window returns and P&L; `sort` is `WEIGHT` (default), `DAY_CHANGE` or `PNL`. Fixture `redesign-portfolio-holdings-analysis.json` |
| Portfolio analytics | `GET /portfolios/{portfolioId}/composition-history?months=&top=` | Weekly-sampled position values; `months` 1..36 (default 6), `top` 1..10 (default 5), else `400`. Fixture `redesign-portfolio-composition-history.json` |
| Risk and stops | `GET /portfolios/{portfolioId}/stop-levels` | One item per stored stop-loss or take-profit level of the portfolio's open positions, nearest first; see "Risk, stops, target weights and rebalance (additive, 2026-11-30)". `404` for an unknown portfolio. Fixture `redesign-stop-levels.json` |
| Risk and stops | `PUT /portfolios/{portfolioId}/positions/{symbol}/stop-levels` | Body `{"stopLoss": <number or null>, "takeProfit": <number or null>}` replaces both levels; a `null` or absent field clears that level. Returns one stop item without an envelope: the `STOP_LOSS` item when `stopLoss` is set, otherwise the `TAKE_PROFIT` item. `400` for a missing, malformed or non-numeric body; `404` for an unknown portfolio; `422` (standard error body) with message `at least one level is required`, `levels must be positive` or `no open position for <SYMBOL>`. Fixture `redesign-stop-level.json` |
| Risk and stops | `DELETE /portfolios/{portfolioId}/positions/{symbol}/stop-levels` | Removes the stored levels of the symbol and answers `204` with no body, also when nothing was stored. `404` for an unknown portfolio. |
| Risk and stops | `GET /stop-levels/upcoming?pinned=&limit=` | The nearest stop items across the default user's portfolios. `pinned` defaults to `true` (pinned portfolios only; `false` includes every portfolio); `limit` 1..50 (default 8). `400` for a `limit` out of range or not an integer, or a `pinned` that is not a boolean. Fixture `redesign-stop-levels.json` |
| Risk and stops | `GET /portfolios/{portfolioId}/risk-alerts?severity=` | Rule-based alerts with `counts` and the `skipped` rules. `severity` is optional (`CRITICAL`, `WARNING` or `INFO`, case-sensitive, else `400`) and filters `items` only. `404` for an unknown portfolio. Fixture `redesign-risk-alerts.json` |
| Risk and stops | `GET /portfolios/{portfolioId}/target-weights` | The stored targets, or the default policy with `isDefault` `true` when none are stored. `404` for an unknown portfolio. Fixture `redesign-target-weights.json` |
| Risk and stops | `PUT /portfolios/{portfolioId}/target-weights` | Body `{"targets": [{"key": <string>, "weight": <number>}]}` replaces every stored target and answers like `GET`. `400` for a missing or malformed body, a missing `targets` or a non-numeric weight; `404` for an unknown portfolio; `422` (standard error body) with message `targets must not be empty`, `invalid key`, `duplicate key <KEY>`, `weight out of range for <KEY>` or `weights must sum to 1`. Fixture `redesign-target-weights.json` |
| Risk and stops | `GET /portfolios/{portfolioId}/rebalance-suggestions?thresholdPp=` | Informational gap between target and current weight per key; no quantity and no order. `thresholdPp` defaults to `5` and must satisfy `0 < thresholdPp <= 100`, else `400` (also when it is not a number). `404` for an unknown portfolio. Fixture `redesign-rebalance-suggestions.json` |
| Comparison | `GET /benchmarks` | The benchmark catalogue: always `UNAVAILABLE` with `items: []` while no benchmark has an approved source (UI2-Q8). The body is exactly `status`, `asOf` and `items`, with no `currency` and no `notes`. See "Comparison, returns heatmap and benchmarks (additive, 2026-11-30)". Fixture `redesign-benchmarks.json` |
| Comparison | `GET /returns/heatmap?refs=&windows=` | Period return per entity and window. `refs` is required (1 to 10 refs); `windows` is a comma-separated list of `1D`, `1W`, `1M`, `3M`, `6M`, `1Y` or `YTD` (default `1D,1W,1M,3M,1Y`, also when blank). `400` for a missing `refs`, an invalid ref, a list of another size or an invalid window; `404` for an unknown portfolio. Fixture `redesign-returns-heatmap.json` |
| Comparison | `GET /comparison/metrics?a=&b=&period=` | Side-by-side metrics of two entities. `a` and `b` are required refs; `period` is `1M`, `3M`, `6M` or `1Y` (default `1Y`, also when blank). `400` for a missing `a` or `b`, an invalid ref or an invalid period; `404` for an unknown portfolio. Fixture `redesign-comparison-metrics.json` |
| Comparison | `GET /comparison/correlation-matrix?refs=` | Pearson correlation of the daily returns of 1 to 10 refs over the last year. `400` for a missing `refs`, an invalid ref or a list of another size; `404` for an unknown portfolio. Fixture `redesign-correlation-matrix.json` |
| Comparison | `GET /comparison/risk-return?refs=&period=` | One volatility and period-return point per ref, in request order. `refs` as above, `period` as in metrics; `400` and `404` as in metrics. Fixture `redesign-risk-return.json` |

### CSV import schema v1

UTF-8 (an initial byte-order mark is ignored), comma separated, first row is the
header, RFC 4180 quoting (quoted fields, doubled quotes, commas inside quotes),
lines end in `\n` or `\r\n`, blank lines are skipped, decimal point `.`, dates
`yyyy-MM-dd`. Header names are case-insensitive and in any order: required
`trade_date`, `action`, `symbol`, `asset_type`, `quantity`, `price`, `currency`,
`fee`, `fx_rate_to_base`; optional `notes`. `action` and `asset_type` use the
`PortfolioTransactionAction` and `PortfolioAssetType` names, case-insensitively.
`trade_date`, `action`, `asset_type` and `currency` are required; an empty `fee` is
`0` and an empty `fx_rate_to_base` is `1`; every other value follows the
`PortfolioTransaction` rules, and a row that fails (including a wrong column count
or a number that does not fit the column) is staged `INVALID` with a message. A row's
`originLocator` is `csv:` plus the lower-case hex SHA-256 of the portfolio id, the
user id and the nine economic values (date, action, symbol, asset type, quantity,
price, currency, fee, fx rate) joined by `U+001F`, numbers as
`stripTrailingZeros().toPlainString()`, codes upper-case, an absent symbol empty;
the n-th identical row of a file gets `#n` (n >= 2). `rowNumber` counts non-blank
data rows from 1. Because the portfolio and user are part of the identity, the same
row imported into another portfolio is a new row (`VALID`), while reordering rows
within a portfolio gives the same locators. A request body over 1,048,576 bytes is
rejected with `400` while it is being read, not after it is fully buffered.

Spring controller annotations are the route authority. `docs/openapi.yaml` is a
generated/supporting artifact and must be regenerated or validated when public
controller contracts change.

## Data-Service API

| Area | Method and path | Contract purpose |
|---|---|---|
| Prices | `GET /api/v1/prices/{symbol}?interval=&range=` | Provider-chain OHLCV; empty list when all providers fail |
| Assets | `GET /api/v1/assets/{symbol}/info` | Provider-chain metadata; 404 when unavailable/unusable |
| Assets | `GET /api/v1/assets/{symbol}/profile` | Nullable company profile: overview, website, country, sector, industry, logo, employee count |
| Assets | `GET /api/v1/assets/{symbol}/market-quote` | Nullable regular/pre-market/post-market snapshot with market state, timestamps, and delay flag |
| Market | `GET /api/v1/market/sessions` | Exchange session states |
| Technical | `GET /api/v1/technical/{symbol}` | Technical indicators |
| Technical | `GET /api/v1/technical/{symbol}/signals` | Signal summary |
| Technical | `GET /api/v1/technical/{symbol}/workspace` | Technical workspace |
| Technical | `POST /api/v1/technical/{symbol}/copilot` | Technical copilot |
| Sentiment | `GET /api/v1/sentiment/{symbol}` | Sentiment analysis; dependency failures are explicit |
| LLM | `POST /api/v1/insight` | Azure OpenAI insight |
| Analysis | `GET /api/v1/full/{symbol}` | Partially degradable combined analysis; unavailable sections are null and logged as `full_analysis_section_unavailable` |
| Analysis | `GET /api/v1/patterns/{symbol}` | Pattern detection |
| Analysis | `POST /api/v1/decision-support` | Decision-support report |
| Agent analysis | `POST /api/v1/agent-analysis` | Metrics-only sequential multi-agent analysis |
| Research | `GET /api/v1/research/fundamental/{symbol}` | Fundamental analysis |
| Research | `GET /api/v1/research/financial-history/{symbol}` | Multi-year annual statement history (`FinancialHistoryResponse`: `symbol`, `status`, `currency`, `period_type`, `fiscal_year_ends`, `series`, `retrieved_at`); fiscal years ascending, series aligned to `fiscal_year_ends`, missing values are JSON `null` (never `0`); `EMPTY` is a 200 with empty lists; 503 when every statement read fails |
| Research | `GET /api/v1/research/valuation/{symbol}` | Valuation metrics including nullable PEG |
| Research | `GET /api/v1/research/risk/{symbol}` | Risk analytics |
| Research | `GET /api/v1/research/earnings/{symbol}` | Earnings analysis |
| Research | `GET /api/v1/research/factors/{symbol}` | Factor analysis; unavailable factor/component values and `dominant_factor` are `null`, while a measured zero remains `0` |
| Research | `GET /api/v1/research/institutional-scores/{symbol}` | Institutional scoring |
| Research | `GET /api/v1/research/composite/{symbol}` | Composite investment score |
| Portfolio | `POST /api/v1/portfolio/optimize` | Optimization |
| Portfolio | `POST /api/v1/portfolio/rebalance-check` | Rebalance threshold analysis |
| Portfolio | `GET /api/v1/portfolio/efficient-frontier/{symbols}` | Efficient frontier calculation |
| Macro | `GET /api/v1/macro/snapshot` | Nullable FRED snapshot |
| Calendar | `GET /api/v1/calendar?symbols=` | Combined FMP calendar |
| Calendar | `GET /api/v1/calendar/earnings?symbols=` | Earnings calendar or empty list |
| Calendar | `GET /api/v1/calendar/economic-events` | Economic events or empty list |
| Backtest | `GET /api/v1/backtest/{symbol}` | Backtest response |
| Chat | `POST /api/v1/chat` | Azure OpenAI chat response |
| Health | `GET /health/provider/yahoo` | Yahoo provider health or 404 when unregistered |
| Health | `GET /health/provider/tiingo` | Tiingo provider health or 404 when unregistered |
| Health | `GET /health/provider/finnhub` | Finnhub provider health or 404 when unregistered |
| Health | `GET /health/providers` | Registered provider health list |
| Health | `GET /health/metrics` | Resolver counters/snapshot |
| Metrics | `GET /metrics` | Prometheus exposition |

Research routes (`/api/v1/research/*`) return 422 insufficient data (for example
fewer than 30 sessions of risk history), 503 when a required dependency is
unconfigured (for example `FINNHUB_API_KEY` for earnings), and 500 with the
generic detail `<section> research failed` for unexpected errors. The Spring
research and technical adapters' `Optional`/list methods treat every non-2xx
response as empty evidence; their outcome-returning methods (`ProviderFetch`,
used by the watchlist research snapshot) map the status instead (see Partial
research).

Data-service error responses for provider rate limits (decision
`docs/product/decisions/2026-10-26-provider-rate-limit-status.md`):

| Status | Body | Header | Meaning |
|---|---|---|---|
| `429` | `{"detail": "Market data provider rate limited"}` | `Retry-After: <whole seconds, rounded up>` only when the provider gave a wait hint | An upstream provider (Yahoo or Tiingo, or Yahoo read directly by the fundamental, valuation and factor services) rate limited the request and no other provider returned data. Applies to every route, including the prices route, which answers `200 []` only when the chain is empty for other reasons |

The detail is a fixed sentence, never provider text. A rate-limited provider is
skipped in favor of the next one in the chain; the 429 is sent only when no
provider returned data. While a provider is blacklisted because rate limits
caused it (60 seconds after three failures, ruling R-1), the 429 is still sent
when no other provider has data, with `Retry-After` set to the remaining
blacklist time (at least 1 second); a provider blacklisted for any other reason
is skipped and the chain answers empty as before. The composite score route
(`/api/v1/research/composite/{symbol}`, ruling R-2) degrades per component: a
rate-limited component is marked `unavailable` with the reason code
`provider_rate_limited` in `breakdown_availability` and listed in
`unavailable_components`, and the rest are computed as before; the route answers
429 only when no component produced data and at least one was rate limited. Finnhub, FMP and FRED rate limits and the Finnhub earnings
route are not translated yet. The Spring backend does not read `Retry-After` yet.

FastAPI router prefixes and decorators are the route authority. The analysis
routes use the direct `/api/v1` paths shown above; do not insert another path
segment between the version prefix and the operation.

## Response and Error Contracts

### Backend errors

Global backend errors use these five fields:

```json
{
  "timestamp": "2026-06-28T10:15:00Z",
  "status": 422,
  "error": "Unprocessable Entity",
  "message": "Technical analysis requires at least 30 candles",
  "path": "/api/v1/technical/AAPL"
}
```

Representative meanings:

| Status | Meaning |
|---|---|
| `400` | Malformed input or request validation failure |
| `404` | Requested persisted/resource evidence does not exist |
| `409` | Request conflicts with persistent state or domain invariants |
| `422` | Syntactically valid input violates a business/analytics rule |
| `429` | A required provider rate limit cannot be degraded |
| `502` | Upstream response is invalid |
| `503` | Required dependency is unavailable and no valid fallback exists |

The frontend types this body as `BackendErrorResponse` in
`frontend/src/api/errors.ts`.

FastAPI normally uses its `{"detail": ...}` HTTP error shape; the five-field
shape above is the Spring public API contract and must not be falsely applied to
internal data-service routes.

### Agent-analysis naming

The Spring response uses snake_case JSON fields for the analysis summaries,
portfolio-manager reasoning, metrics, generation time, and cache status. The cache
flag is `from_cache`; consumers must not silently rename it to `fromCache`.

### Instrument type and `UNRESOLVED` (additive, 2026-10-17)

- `GET /api/v1/assets/{symbol}/info` (data-service) adds nullable `quote_type`: the provider-reported instrument class (`yfinance` `quoteType`), or `null` when the provider gives none. Other providers leave it `null`.
- Spring `type` on `/api/v1/assets*` and watchlist research rows is a string. It is now one of `STOCK`, `ETF`, `INDEX`, `CRYPTO`, `FOREX`, or `UNRESOLVED`. `UNRESOLVED` means no provider or trusted mapping established the type; it is never eligible for stock or ETF evaluation and is never inferred from names, exchanges, or symbol spelling.
- Provider mapping: `EQUITY`→`STOCK`, `ETF`→`ETF`, `INDEX`→`INDEX`, `CRYPTOCURRENCY`→`CRYPTO`, `CURRENCY`→`FOREX`; anything else or absent→`UNRESOLVED`.
- `V7__relabel_unresolved_asset_types.sql` relabels persisted `STOCK` rows with `metadata_status=UNAVAILABLE` as `UNRESOLVED`. `VERIFIED` and `PARTIAL` rows are unchanged. Re-adding a symbol re-resolves it. See `docs/product/decisions/2026-10-22-oq5-unresolved-instrument-migration.md`.
- The frontend labels types in Turkish (`assetTypeLabel`). `UNRESOLVED` or a missing type reads "Tür bilinmiyor".

### C0a availability fields (additive, 2026-10-15)

C0a added a `SectionAvailability` value object to four data-service response
bodies. These fields are **additive** — existing fields are unchanged. Spring
adapters other than the composite and agent-analysis ones still ignore them because
Jackson's default `FAIL_ON_UNKNOWN_PROPERTIES = false` drops unknown properties. The
composite adapter (`DataServiceResearchAdapter`) now consumes `breakdown_availability`
and `unavailable_components` (null when an older data-service omits them) and the
smart report exposes them as `sectionStatus` (see below). The agent-analysis adapter
(`DataServiceAgentAnalysisAdapter`) consumes `decision_availability` (absent from an
older data-service: unknown) and exposes it as `decision_status`: `available` becomes
`OK`; `unparseable`, `unavailable` and `insufficient` become `FAILED` with the reason
code unchanged; an absent or unknown status is `null`, never `OK`.

`SectionAvailability` shape:

```json
{ "status": "available | unavailable | insufficient | unparseable",
  "unavailable_reason": "<snake_case code> | null" }
```

Rules: `available` → `unavailable_reason` is null. All other statuses →
`unavailable_reason` is required and must match `^[a-z][a-z0-9_]{0,63}$`. The
object is immutable; use factory methods `.available()`, `.unavailable(reason)`,
`.insufficient(reason)`, `.unparseable(reason)`.

| Response | New field(s) | Notes |
|---|---|---|
| `SentimentAnalysisResponse` (`GET /api/v1/sentiment/{symbol}`) | `availability: SectionAvailability` | reflects news article and LLM parse quality |
| `EnhancedSentimentResponse` (`GET /api/v1/full/{symbol}` → `.sentiment`) | `news_availability`, `analyst_availability`, `insider_availability: SectionAvailability`; `unavailable_components: list[str]` | per sub-source signal quality |
| `CompositeInvestmentScore` (`GET /api/v1/research/composite/{symbol}`) | `breakdown_availability: dict[str, SectionAvailability]`; `unavailable_components: list[str]` | keyed by breakdown field name; not-mapped inputs report `factor_score_not_mapped` |
| `AgentAnalysisResponse` (`POST /api/v1/agent-analysis`) | `decision_availability: SectionAvailability` | reflects portfolio-manager JSON parse quality |

**Planning Finding 1 (PF-1), fixed 2026-10-23:** `composite_score_service` now
reads factor scores from `FactorAnalysisResponse.scores`, the valuation grade from
`ValuationResponse.metrics` and the earnings score from
`EarningsAnalysisResponse.metrics`, so provider-backed components are `available`.
The `*_not_mapped` reason codes remain only for an unexpected response shape.

**No neutral defaults (2026-10-23).** A breakdown component without evidence is
`null`, never the former neutral `50`. `overall_score` is the weighted average
of the non-null components only, with the weights renormalised:
fundamental .25, valuation .20, quality .15, growth .10, momentum .10, risk .10,
earnings .05, sentiment .05. When those components carry less than half of the
total weight, `overall_score`, `grade`, and `recommendation` are `null`. The
existing confidence cap (≤69 when fewer than half of the six inputs answered)
still applies. Spring maps these fields as nullable `Integer`/`String`, the
opportunity radar skips a `null` overall score without logging an error, and the
LLM context labels unknown values "unavailable".

**Smart report `sectionStatus` (additive, 2026-10-26).** `GET /reports/smart/{symbol}`
keeps every existing field and adds `sectionStatus`:
`{ "overall": <status|null>, "components": { "<component>": { "status": <status|null>, "reason": <string|null> } } }`.
Component keys are the data-service `breakdown_availability` keys unchanged
(`fundamental_score`, `valuation_score`, ... `sentiment_score`); `status` is a
`WatchlistResearchStatus` value and `reason` is the data-service reason code unchanged.
A component reported `available` whose score is null has `status` `null` (R-7).
`sectionStatus` is `null` when the composite carried no availability (older data-service
or a cache entry written before this field). Mapping and precedence are in
`domain-and-data.md`; decision record
`docs/product/decisions/2026-10-26-section-status-smart-report.md`.
The Stock Detail smart-report UI renders it as a per-component status pill and reason, a "Durum bilinmiyor" note when it is absent or `null`, and an incomplete-evidence note when the overall status is not `OK` (see `architecture.md`).

### Portfolio analytics (additive, 2026-10-30)

Redesign slice S1 adds the eight routes listed under "Portfolio analytics" above
(`PortfolioAnalyticsController`, user `default`). Nothing existing changed. The
requirement source is `docs/spec/proposed/ui-redesign-v2.md`; the choices the
requirements left open are in
`docs/product/decisions/2026-10-30-redesign-s1-portfolio-analytics.md`. Semantics
(valuation, currency rule, sleeve returns) are in `domain-and-data.md`.

Envelope (every response, including `UNAVAILABLE` and `EMPTY`; HTTP `200`):

| Field | Meaning |
|---|---|
| `status` | `AVAILABLE`, `PARTIAL`, `EMPTY` or `UNAVAILABLE` |
| `asOf` | ISO-8601 UTC instant: the observation time of the newest close used, else the request time |
| `currency` | The portfolio `baseCurrency`; `null` only on the overview when its portfolios use different base currencies (or none match) |
| `notes` | Array of strings, possibly empty; the reason for every `null`, gap or exclusion |

Wire rules:

- Fractions are ratios (`0.25` = 25 %), rounded to 6 decimals; money is rounded to
  4 decimals, `HALF_UP`; both are JSON numbers. The one exception is
  `weightDelta1M`, in percentage points (`2.5` = 2.5 pp), rounded to 4 decimals.
- Missing evidence is `null` (or an empty list) with a status and a note; it is
  never `0`, a cost-based value or an estimate.
- `PortfolioCard.market` and, in one case, `aggregate.criticalRiskCount` are omitted from
  the JSON (not `null`) because the frontend schema marks them optional but not nullable.
  `market` is omitted until instrument identity has a source (OQ-2);
  `criticalRiskCount` is an integer since slice S2 and is omitted only when the overview
  answers `UNAVAILABLE` for a `market` or `riskLevel` filter (see "Risk, stops, target
  weights and rebalance (additive, 2026-11-30)").
- `400` (standard error body): `limit`/`offset`/`months`/`top` out of range, missing
  or unknown `by`, unknown `market`/`riskLevel`/`sort` value, missing `pinned`.
  `404`: unknown `portfolioId` (standard error body, message `Portfolio not found: <id>`).

Per route (fields beyond the envelope):

| Route | Fields |
|---|---|
| overview | `total` (matching portfolios before paging), `items[]` (`portfolioId`, `name`, `pinned`, `positionCount`, `value`, `dayChange`, `dayChangePct`, `returnPct`, `riskScore`, `riskLevel`, `pricingComplete`; `market` omitted), `aggregate` (`portfolioCount`, `value`, `dayChange`, `dayChangePct`, `criticalRiskCount`) |
| pin | `portfolioId`, `pinned` |
| summary | `portfolioId`, `value`, `cash` (always `null`), `dayChange`, `dayChangePct`, `unrealizedPnl`, `unrealizedPnlPct`, `realizedPnlYtd`, `pricingComplete`, `unpricedSymbols[]` |
| allocation | `total`, `limitWeight` (`0.45` for `SECTOR`, `0.25` for `HOLDING`), `slices[]` (`key`, `label`, `value`, `weight`) |
| gains | `winners`, `losers`, `net`, `items[]` (`symbol`, `pnl`, `pnlPct`) |
| monthly-returns | `positiveMonths`, `best`/`worst` (`{month, value}` or `null`), `items[]` (`month` as `yyyy-MM`, `returnPct`) |
| holdings/analysis | `cashWeight` (always `null`), `items[]` (`symbol`, `name`, `sector`, `quantity`, `avgCost`, `price`, `value`, `weight`, `weightDelta1M`, `return1D`, `return1W`, `return1M`, `pnl`, `pnlPct`) |
| composition-history | `dates[]` (`yyyy-MM-dd`), `series[]` (`key`, `values[]` aligned to `dates`; `null` where held but unpriced) |

Overview behavior:

- Order: pinned portfolios first, then `portfolioId` ascending. `pinned=true` keeps
  pinned portfolios only. `total` counts matching portfolios before `limit`/`offset`;
  `aggregate` covers all matching portfolios, not just the page.
- `market=BIST` or `US` answers `status` `UNAVAILABLE`, `items: []`, `total: 0`, note
  `market scope needs instrument identity, which has no source yet (OQ-2)`. The
  backend never guesses a market from a symbol suffix.
- `riskLevel` given answers `UNAVAILABLE`, `items: []`, `total: 0`, note
  `risk levels await owner confirmation of the risk score (UI2-Q6)`. `riskScore` and
  `riskLevel` on cards are always `null` (UI2-Q6 stays open).
- No matching portfolios: `EMPTY`. Otherwise the status is the worst card status
  (`UNAVAILABLE` > `PARTIAL` > `AVAILABLE`); an `EMPTY` card counts as `AVAILABLE`.
- Mixed base currencies: `currency` is `null`, `aggregate.value`, `dayChange` and
  `dayChangePct` are `null`, note
  `portfolios use different base currencies; no FX conversion`.
- `aggregate.value`/`dayChange` sum the portfolios that hold something; a portfolio
  with no holdings contributes 0 while its card values stay `null`. Any non-empty
  portfolio with a `null` value makes the aggregate value `null`.
- A card's `pricingComplete` is true when its snapshot status is `AVAILABLE` or `EMPTY`.

Other behavior:

- Status of summary, allocation, gains, holdings/analysis and a card: no open
  holdings `EMPTY`, all priced `AVAILABLE`, some priced `PARTIAL`, none `UNAVAILABLE`.
  Totals are `null` unless every holding is priced; every `weight` is `null` when
  its total is `null`; per-item values of priced holdings are still returned.
- Notes written by the backend: `<SYMBOL>: no price history`,
  `<SYMBOL>: currency <CCY> differs from base <BASE>; no FX conversion`,
  `cash is not modelled by the ledger` (summary, allocation, holdings/analysis; the
  gains response omits it), `weightDelta1M unavailable: <SYMBOL> not priced one month ago`,
  `<SYMBOL>: no close on or before <yyyy-MM-dd>`,
  `return undefined on <yyyy-MM-dd>: non-positive base` (at most three),
  `history range capped at 5y` (monthly-returns when `months + 1` exceeds 60),
  `<SYMBOL>: last close <yyyy-MM-dd>` (a priced holding whose last close is more than
  5 calendar days before the request date; summary, allocation, gains,
  holdings/analysis), `dayChange unavailable: <SYMBOL> has no previous close`,
  `weightDelta1M unavailable: nothing held on <yyyy-MM-dd>`, and on the overview
  `aggregate unavailable: <N> portfolio(s) not fully priced` (single base currency
  but a matching portfolio has a `null` value or day change; the mixed-currency note
  `portfolios use different base currencies; no FX conversion` is not repeated).
- No `CASH` slice is ever emitted. Sector slices use key `UNCLASSIFIED`, label
  `Sınıflandırılmamış`, for holdings without a sector; `HOLDING` slices use the
  symbol as key and label. Slices sort by value descending, `null` last, ties by key.
- gains `items` sort by `pnl` descending, `null` last, ties by symbol.
  holdings/analysis sorts by the chosen key descending (`WEIGHT` = `weight`,
  `DAY_CHANGE` = `return1D`, `PNL` = `pnl`), `null` last, then by value descending,
  then symbol.
- Prices come from `PriceRefreshService.getFreshHistory` (daily); a symbol whose
  fetch throws is treated as having no price history. No provider is called by the
  controller.
- monthly-returns status: no active transactions or nothing ever bought `EMPTY`; all
  months non-null `AVAILABLE`; some `PARTIAL`; none `UNAVAILABLE`. composition-history
  status: nothing held in the window `EMPTY`; no `null` `AVAILABLE`; some `PARTIAL`;
  every value `null` or no close at all `UNAVAILABLE`.

### Risk, stops, target weights and rebalance (additive, 2026-11-30)

Redesign slice S2 adds the eight operations (seven paths) listed under "Risk and
stops" above (`PortfolioRiskController`, user `default`). All of them are additive;
the only change to an existing response is `aggregate.criticalRiskCount` and the
`riskLevel` filter note of the S1 overview (see "Overview changes" below). The
requirement source is `docs/spec/proposed/ui-redesign-v2.md`; the choices the
requirements left open are in
`docs/product/decisions/2026-11-30-redesign-s2-risk-stops.md`. Rules, thresholds and
storage are in `domain-and-data.md`; earnings-calendar failure handling is in
`operations.md`.

Envelope: every response except the stop-level `PUT` and the `DELETE` uses the
envelope of "Portfolio analytics" above (`status`, `asOf`, `currency`, `notes`; HTTP
`200`, including `EMPTY` and `UNAVAILABLE`). `currency` is the portfolio
`baseCurrency`; on `GET /stop-levels/upcoming` it is `null` when the matching
portfolios use different base currencies (note
`portfolios use different base currencies`) or when none match. The stop-level `PUT`
answers one stop item without an envelope; the `DELETE` answers `204` with no body.

Wire rules:

- Fractions (`distance`, `weight`, `target`, `current`, `observed`, `limit`) are ratios
  at 6 decimals, `HALF_UP`. `gapPp` is in percentage points at 4 decimals and
  `notionalToClose` is money at 4 decimals. A stop item's `price` is the stored close
  as received and its `level` is stored at 6 decimals. All are JSON numbers.
- Missing evidence is an explicit `null` (`price`, `distance`, `riskScore`, `riskLevel`,
  `symbol`, `observed`, `limit`, `current`, `gapPp`, `direction`, `notionalToClose`,
  `currency`) with a status and a note or a `skipped` entry; it is never `0` or an
  estimate. A stop item's `portfolioName`, `type` and `status` and an alert's `action`
  are always present.
- `400` (standard error body): a missing or malformed JSON body (message
  `Malformed or missing request body`), a non-numeric level or weight, a missing
  `targets`, `limit` outside 1..50 (message `limit must be between 1 and 50`) or not an
  integer, `pinned` not a boolean, `severity` other than `CRITICAL`, `WARNING` or
  `INFO` (case-sensitive), `thresholdPp` not a number or outside `0 < thresholdPp <= 100`
  (message `thresholdPp must be greater than 0 and at most 100`), a non-numeric
  `portfolioId`.
- `404`: unknown `portfolioId` (standard error body, message `Portfolio not found: <id>`).
- `422` (standard error body, messages in the route table above): a stop-level or
  target-weight rule is broken.
- Check order: on both `PUT`s `404` comes before `422`; a `PUT .../target-weights` body
  without `targets` is `400` before any lookup; `rebalance-suggestions` and `upcoming`
  validate their parameters (`400`) before loading anything.

Per route (fields beyond the envelope):

| Route | Fields |
|---|---|
| stop-levels, upcoming | `thresholds` (`atRisk` `0.03`, `near` `0.07`), `items[]` (`portfolioId`, `portfolioName`, `symbol`, `type`, `price`, `level`, `distance`, `status`) |
| stop-level `PUT` | One item as in the row above, with no envelope |
| risk-alerts | `riskScore` and `riskLevel` (both always `null`), `policyVersion`, `counts` (`critical`, `warning`, `info`), `items[]` (`code`, `severity`, `title`, `message`, `symbol`, `observed`, `limit`, `action`), `skipped[]` (`symbol`, `rule`, `reason`) |
| target-weights | `isDefault`, `targets[]` (`key`, `weight`) |
| rebalance-suggestions | `thresholdPp` (the value used), `items[]` (`key`, `target`, `current`, `gapPp`, `direction`, `notionalToClose`) |

Stop levels:

- `type` is `STOP_LOSS` or `TAKE_PROFIT`; `status` is `BREACHED`, `AT_RISK`, `NEAR`,
  `SAFE` or `NA`. `distance` is signed: positive means room left before the level.
  The buckets are in `domain-and-data.md`. A holding without a usable close has `price`
  and `distance` `null` and status `NA`.
- There is one item per stored level, so a position with both levels yields two items.
  Items sort by `distance` ascending (`null` last), then `symbol`, then `STOP_LOSS`
  before `TAKE_PROFIT`, then `portfolioId`.
- Status of the list: no item `EMPTY`; every item priced `AVAILABLE`; some priced
  `PARTIAL`; none priced `UNAVAILABLE`. `asOf` is the observation time of the newest
  close used, else the request time.
- `upcoming` cuts the ordered items to `limit` after ordering; `status` and `notes`
  describe the whole uncut set.
- Notes written by the backend: `<SYMBOL>: position closed; stored levels ignored` (a
  stored row whose symbol is no longer an open position; the row is kept, not
  deleted), `<SYMBOL>: levels are in <CCY>` (the holding's currency differs from the
  portfolio base; a stop compares instrument prices and needs no FX) and, on
  `upcoming`, `portfolios use different base currencies`.

Risk alerts. Each alert has these fixed values (`<d>`, `<w>` and `<p>` are percents with
one decimal, a `.` separator and a `%` prefix, for example `%-21.4`):

| Code | Severity | `symbol` | `observed` | `limit` | `action` | `title` | `message` |
|---|---|---|---|---|---|---|---|
| `STOP_BREACHED` | `CRITICAL` | the symbol | distance | `0` | `VIEW_STOP` | `Stop seviyesi aşıldı` | `<SYMBOL> fiyatı zarar durdur seviyesinin altında.` |
| `STOP_AT_RISK` | `WARNING` | the symbol | distance | `0.03` | `VIEW_STOP` | `Stop seviyesine çok yakın` | `<SYMBOL> zarar durdur seviyesine %<d> uzaklıkta.` |
| `HOLDING_CONCENTRATION` | `WARNING` | the symbol | weight | `0.25` | `REVIEW` | `Tek varlık yoğunlaşması` | `<SYMBOL> portföyün %<w> kadarını oluşturuyor (sınır %25.0).` |
| `SECTOR_CONCENTRATION` | `WARNING` | `null` | sector weight | `0.45` | `REVIEW` | `Sektör yoğunlaşması` | `<sector label> sektörü portföyün %<w> kadarını oluşturuyor (sınır %45.0).` |
| `DEEP_LOSS` | `WARNING` | the symbol | `pnlPct` | `-0.20` | `REVIEW` | `Derin zarar` | `<SYMBOL> maliyetine göre %<p> zararda (sınır %-20.0).` |
| `UPCOMING_EARNINGS` | `INFO` | the symbol | `null` | `null` | `VIEW_CALENDAR` | `Yaklaşan bilanço` | `<SYMBOL> <yyyy-MM-dd> tarihinde finansal sonuç açıklayacak.` |

- `riskScore` and `riskLevel` are `null` and `policyVersion` is `s2-default-2026-11-30`.
  `notes` holds the S1 snapshot notes, unfiltered, followed by
  `risk score awaits owner confirmation (UI2-Q6)`. The snapshot notes are
  `<SYMBOL>: no price history`, `<SYMBOL>: currency <CCY> differs from base <BASE>; no FX conversion`,
  `<SYMBOL>: last close <yyyy-MM-dd>`, `dayChange unavailable: <SYMBOL> has no previous close` and
  `cash is not modelled by the ledger`.
- `items` sort by severity (`CRITICAL`, `WARNING`, `INFO`), then code in the table
  order, then `symbol` (`null` last), then `observed` descending (`null` last), then
  `message`. `severity` filters `items` only; `counts` always count every alert.
- `skipped[]` lists the rules that could not be evaluated; a skipped rule is never a
  pass. The codes and reasons are in `domain-and-data.md`. Entries sort by rule
  (`STOP_BREACHED`, `STOP_AT_RISK`, `HOLDING_CONCENTRATION`, `SECTOR_CONCENTRATION`,
  `DEEP_LOSS`, `HIGH_BETA`, `LOW_CASH`, `IDLE_CASH`, `UPCOMING_EARNINGS`), then `symbol`
  (`null` last), then `reason`. `HIGH_BETA`, `LOW_CASH` and `IDLE_CASH` can only appear
  here; they never raise an alert.
- Status: no open holdings `EMPTY` (no `items`, no `skipped`, zero `counts`). Otherwise
  the S1 snapshot status (`AVAILABLE`, `PARTIAL`, `UNAVAILABLE`), lowered from
  `AVAILABLE` to `PARTIAL` when the earnings fetch failed. The always-skipped
  `HIGH_BETA` and cash rules do not lower it. `asOf` is the snapshot `asOf`.

Target weights:

- Stored rows: `isDefault` `false`, `targets` ordered by key with `CASH` last, status
  `AVAILABLE`, `notes` empty. No stored rows: `isDefault` `true`, the default policy
  of `domain-and-data.md` and the note
  `default policy: equal weight with a 5% cash target`; with no open holdings
  `targets` is `[]` and the status is `EMPTY`, and the note is still present.
- `PUT` replaces every stored row in one transaction and answers like `GET`. Keys are
  trimmed and upper-cased; a key that is not held is allowed; `CASH` is the cash
  target. `asOf` is the request time.
- Reading or writing stored targets makes no price fetch; only the default policy
  loads prices.

Rebalance suggestions:

- Informational only (X-8): no quantity is computed and no order is created. The
  existing `POST /portfolio/rebalance-check` is unchanged.
- `items` has one row per non-cash target key and per open symbol, plus a `CASH` row
  when a cash target exists. The `target` of a non-cash row is renormalized over the
  invested part (`domain-and-data.md`). The `CASH` row carries its stored `target`
  and `null` `current`, `gapPp`, `direction` and `notionalToClose`, and is always
  last. Other rows sort by `|gapPp|` descending (`null` last), then key.
- `direction` is `INCREASE`, `REDUCE` or `NONE`; `notionalToClose` is signed money
  (positive means increase) and is set only for `INCREASE` and `REDUCE`.
- Status: no open holdings and no stored targets `EMPTY` (`items: []`, notes are the
  snapshot notes only); open holdings the snapshot status; stored targets but no open
  holdings `AVAILABLE`. When the open holdings cannot be measured (`snapshot.value` is
  `null` or not positive) every row has `null` `current`, `gapPp`, `direction` and
  `notionalToClose`, and `target` is still the renormalized value.
- Notes written by the backend, besides the S1 snapshot notes:
  `cash is not modelled by the ledger; holding gaps are measured within the invested part`
  (it replaces the snapshot note `cash is not modelled by the ledger`) and
  `nothing is held` (stored targets, no open holdings). `asOf` is the snapshot `asOf`.

Overview changes (S1 route):

- `aggregate.criticalRiskCount` is the number of matching portfolios (all of them, not
  just the page) with at least one open holding whose `STOP_LOSS` item has status
  `BREACHED`. It is `0` when no portfolio matches or none is breached, and it is
  omitted from the JSON only when the overview answers `UNAVAILABLE` for a `market` or
  `riskLevel` filter, because no portfolio was evaluated. Take-profit levels are not
  counted.
- A stop loss without a usable close (status `NA`) is not counted, and `notes` gains
  `criticalRiskCount: <n> stop level(s) could not be evaluated` (`<n>` over all
  matching portfolios; appended after the other notes).
- The `riskLevel` filter still answers `UNAVAILABLE`, now with the note
  `risk levels await owner confirmation of the risk score (UI2-Q6)`. Card `riskScore`
  and `riskLevel` stay `null`.

### Comparison, returns heatmap and benchmarks (additive, 2026-11-30)

Redesign slice S3 adds the five routes listed under "Comparison" above
(`ComparisonController`, user `default`). All of them are additive; the one change
outside them is the answer to a missing required query parameter (see "Wire rules").
The `/comparison/...` paths do not overlap the legacy `/portfolio/performance/comparison`.
The requirement source is `docs/spec/proposed/ui-redesign-v2.md`; the choices the
requirements left open are in `docs/product/decisions/2026-11-30-redesign-s3-comparison.md`.
The anchor, windows, daily returns and formulas are in `domain-and-data.md`; the
risk-free rate settings are in `operations.md`.

Refs. An entity is named by a ref:

| Ref | Entity | `label` |
|---|---|---|
| `ALL` | Every portfolio of the default user, valued as one combined book | `Toplam portföy` |
| `PORTFOLIO:<id>` | One portfolio; `<id>` is a positive integer | the portfolio name |
| `BENCHMARK:<CODE>` | A benchmark; `<CODE>` is 1 to 16 letters or digits, upper-cased before use | the code |

- `ALL`, `PORTFOLIO:` and `BENCHMARK:` are case-sensitive. A response `ref` is the
  canonical form (`ALL`, `PORTFOLIO:<id>`, `BENCHMARK:<CODE>` with an upper-case code).
- `refs` is a comma-separated list of 1 to 10 refs; each item is trimmed, and order and
  duplicates are kept (a repeated ref is answered at every position and computed once).
  `a` and `b` are single refs and are not trimmed.

Envelope: every response except `GET /benchmarks` uses the envelope of "Portfolio
analytics" above (`status`, `asOf`, `currency`, `notes`; HTTP `200`, including `EMPTY`
and `UNAVAILABLE`). `GET /benchmarks` carries `status`, `asOf` and `items` only.

- `currency` is the common base currency of the entities that have one. It is `null`
  when they differ (note
  `entities use different base currencies; each return is in its own currency`) and when
  none has one (only benchmarks, an `ALL` that is not computed, or an `ALL` without
  portfolios).
  A portfolio that never bought anything keeps its base currency.
- `asOf` is the newest observation time among the computed entities, else the request
  time. An entity's observation time is the newest last observation of a symbol it bought
  that is priced in its base currency; an entity with none (for example every symbol of
  it is recorded in another currency) contributes none. On `GET /benchmarks` it is the
  request time.

Wire rules:

- Fractions (`periodReturn`, `volatility`, `maxDrawdown`, `bestDay`, `worstDay`,
  `positiveDayRatio`, every heatmap value, every risk-return value) are ratios rounded to
  6 decimals, `HALF_UP`. `sharpe`, `correlation` and every matrix cell are rounded to
  4 decimals. `riskFreeRate` is the configured decimal as given (`0.35` = 35 %). All are
  JSON numbers; each statistic is computed once in double precision and rounded once.
- Every field is always present. Missing evidence is an explicit `null` with a status and
  a note; it is never `0` or an estimate. `beta` is always `null`.
- `400` (standard error body): `invalid ref <value>`, `refs must contain 1 to 10 entries`
  (a blank or oversized list), `invalid period <value>` (any value other than `1M`, `3M`,
  `6M` or `1Y`, case-sensitive), `invalid window <value>` (any item, after trimming, other
  than `1D`, `1W`, `1M`, `3M`, `6M`, `1Y` or `YTD`, case-sensitive, empty items included) and
  `Required parameter '<name>' is missing` for a missing `refs`, `a` or `b`. The
  missing-parameter handler is global: before slice S3 a missing required query parameter
  fell through to the general handler and answered `500`.
- `404`: an unknown `PORTFOLIO:<id>` (standard error body, message
  `Portfolio not found: <id>`). `ALL` never answers `404`.
- Check order: every parameter is validated (`400`) first, then every distinct ref is
  resolved (`404`), and only then are prices loaded. A rejected request makes no price
  fetch.

Per route (fields beyond the envelope):

| Route | Fields |
|---|---|
| benchmarks | `items[]` (`code`, `name`, `kind`, `currency`, `source`); always `[]` today |
| heatmap | `windows[]` (the request echoed in order), `rows[]` (`ref`, `label`, `values[]`: one value per window, in window order) |
| metrics | `riskFreeRate`, `riskFreeSource`, `correlation`, `a` and `b` (`ref`, `label`, `periodReturn`, `volatility`, `sharpe`, `maxDrawdown`, `beta`, `bestDay`, `worstDay`, `positiveDayRatio`), `better` |
| correlation-matrix | `labels[]` (one per requested ref), `matrix[][]` (square, aligned with `labels`) |
| risk-return | `points[]` (`ref`, `label`, `volatility`, `periodReturn`), one per requested ref |

Benchmarks:

- `GET /benchmarks` answers `UNAVAILABLE`, `items: []`. The reason (UI2-Q8: no benchmark
  series has an approved data source) is not on the wire, because the body has only
  `status`, `asOf` and `items`; it is visible as the status and in this document.
- A well-formed `BENCHMARK:<CODE>` ref is accepted, but every value for it is `null`, its
  entity status is `UNAVAILABLE` and its label is the code.

Entities that are not computed (all their values are `null`):

| Entity | Entity status | Notes |
|---|---|---|
| `BENCHMARK:<CODE>` | `UNAVAILABLE` | `BENCHMARK:<CODE>: no benchmark series has an approved source (UI2-Q8)` |
| `ALL` when the portfolios use different base currencies | `UNAVAILABLE` | `portfolios use different base currencies; no FX conversion` |
| `ALL` when one symbol is recorded in several currencies (`BUY`, `SELL` or `DIVIDEND`, across all portfolios) | `UNAVAILABLE` | one note per such symbol, symbols in alphabetical order: `<SYMBOL>: recorded in several currencies (<CCY1>, <CCY2>[, ...]); no FX conversion`, currencies upper-cased and sorted |
| `ALL` without portfolios, or a portfolio or `ALL` that never bought anything | `EMPTY` | none |
| A portfolio (or `ALL`) none of whose bought symbols has any close | `UNAVAILABLE` | the unpriced notes below, each prefixed `<ref>: ` |

Metrics (`GET /comparison/metrics`):

- `better` is an object with exactly the keys `periodReturn`, `volatility`, `sharpe`,
  `maxDrawdown`, `beta`, `bestDay`, `worstDay`, `positiveDayRatio`, in that order, each
  `A`, `B` or `NONE`. Higher wins, except `volatility`, where lower wins. A tie of the
  rounded wire values, or a `null` on either side, gives `NONE`; `beta` is always `NONE`.
- `correlation` is the Pearson coefficient of the two entities' daily returns on the days
  both have one; `null` without 20 common daily returns, with a zero-variance side, or
  when either entity is not computed.
- `riskFreeRate` and `riskFreeSource` are those configured for the response `currency`
  (`operations.md`); both are `null`, and `sharpe` is `null`, when none is configured
  or the response has no `currency`.
- The metric values and their evidence rules (window, coverage, minimum sample) are in
  `domain-and-data.md`.

Correlation matrix:

- `matrix[i][j]` is the correlation of the entities at positions `i` and `j` over the
  window `(anchor - 1 year, anchor]`. The matrix is symmetric. The diagonal is `1.0000`
  when the entity has 20 or more defined daily returns in the window, else `null`; it is also
  `null` for a series with zero variance, because the coefficient is undefined there. An
  off-diagonal cell is `null` without 20 common daily returns or with a zero-variance
  side (no note for the zero variance), and any cell involving an entity that is not
  computed is `null`.

Risk-return:

- A point's `volatility` and `periodReturn` follow the metrics rules for the `period`
  (`volatility` needs 20 daily returns; `periodReturn` needs coverage and no undefined
  day). `sharpe` is not part of a point.

Heatmap:

- A value is the `periodReturn` of its window (coverage and no undefined day; no minimum
  sample). Every row has one value per window, in window order; `windows` echoes the
  request.

Status. In the metrics answer each entity counts as `EMPTY` (it never bought anything,
or it is `ALL` without portfolios), `UNAVAILABLE` (a benchmark, an `ALL` that is not
computed, a portfolio none of whose bought symbols has a close, or no non-null metric),
`AVAILABLE` (every metric except `beta` is non-null; `sharpe` is excused while no
risk-free rate applies) or `PARTIAL`.
For the matrix, the heatmap and risk-return the unit is a cell: every matrix cell
(diagonal included), every heatmap value, and the `volatility` and the `periodReturn` of
every point. A cell is `EMPTY` if an involved entity is `EMPTY`, else `AVAILABLE` when it
is non-null, else `UNAVAILABLE`. The response status is:

| Units | Response `status` |
|---|---|
| every unit `EMPTY` | `EMPTY` |
| every unit `AVAILABLE` | `AVAILABLE` |
| none `AVAILABLE` or `PARTIAL` | `UNAVAILABLE` |
| anything else | `PARTIAL` |

The permanent gaps (`beta`, and `sharpe` while no risk-free rate applies) do not lower
the status, and an `EMPTY` unit beside an `AVAILABLE` one makes the response `PARTIAL`.

Notes written by the backend (`<ref>` is the canonical ref; notes are de-duplicated and
keep the order of first appearance):

- Unpriced and close-less holdings, prefixed with the ref: `<ref>: <SYMBOL>: no price history`,
  `<ref>: <SYMBOL>: currency <CCY> differs from base <BASE>; no FX conversion` and
  `<ref>: <SYMBOL>: no close on or before <yyyy-MM-dd>`. A computed entity lists them for
  the dates after the earliest window start of the request.
- `<ref>: prices end on <yyyy-MM-dd>, before the anchor <yyyy-MM-dd>` (every route): the
  newest close among the symbols the computed entity ever bought is before the anchor of
  the request. The entity keeps its values and its status; an entity that is not computed
  never has this note.
- `<ref>: history shorter than <window>` (`<window>` is the `period` on metrics and
  risk-return and the window code on the heatmap): the entity's first purchase is after
  the window start.
- `<ref>: <k> daily return(s) undefined in the window` (metrics and risk-return) and
  `<ref>: <k> daily return(s) undefined in the <WINDOW> window` (heatmap, with the window
  code): `<k>` days of the window have no defined return.
- `<ref>: fewer than 20 daily returns` (metrics, risk-return and correlation matrix):
  fewer than 20 defined daily returns in the window.
- `correlation needs 20 common daily returns` (metrics and correlation matrix): two
  computed entities have fewer than 20 common defined days. It is not added when an
  entity is not computed, nor when the days suffice but a side has zero variance.
- `entities use different base currencies; each return is in its own currency`.
- Metrics only: `no common currency; Sharpe is null` (some entity is computed and the
  entities use different base currencies), `no risk-free rate configured for <CCY>; Sharpe is null`
  (some entity is computed, the currency is common and no rate is configured for it) and
  `beta needs a BIST 100 series, which has no approved source (UI2-Q8)` (always).
- The notes of the entities that are not computed, as in the table above.

### Shared contract fixtures

`docs/contracts/fixtures/` holds representative Spring response bodies that both
test suites read. Backend `@WebMvcTest` classes assert that a real serialized
response has the same field-path set as the fixture; frontend Vitest parses each
fixture with a strict schema mirroring the types exported through
`frontend/src/api/client.ts`. Fixture values
are test data, not market data. Covered today: portfolio summary, performance,
enriched positions, the smart report, the backend error body, the eight
`redesign-portfolio-*.json` portfolio-analytics responses, the S2 responses
`redesign-stop-levels.json`, `redesign-stop-level.json`, `redesign-risk-alerts.json`,
`redesign-target-weights.json` and `redesign-rebalance-suggestions.json`, and the S3
responses `redesign-benchmarks.json` (shape-only: its item is invented, because the live
answer has no items), `redesign-returns-heatmap.json`, `redesign-comparison-metrics.json`,
`redesign-correlation-matrix.json` and `redesign-risk-return.json`.

### Partial research

Watchlist and report aggregation preserve successful sections when another
provider fails. Watchlist sections expose one of `OK`, `STALE`, `EMPTY`, `FAILED`,
`RATE_LIMITED`, `INSUFFICIENT_DATA`, or `PENDING_REFRESH`, plus source/message data
where supported.

**Watchlist research-snapshot section status (2026-10-26).** For the
`technical`, `fundamentals`, `earnings` and `institutional` sections of
`GET /watchlists/{id}/research-snapshot`, the status comes from the outcome of the
data-service call, not from message text. Endpoint path, field names and the
seven status strings are unchanged; only which status is returned changes.

| Data-service result | Section status | Section message |
|---|---|---|
| 200 with data | `OK` | none |
| 200 with no body or no usable data, or 404 | `EMPTY` (no data exists) | `Provider returned no data` |
| 422 | `INSUFFICIENT_DATA` | `Insufficient history` |
| 429 | `RATE_LIMITED` | `Provider rate limited` |
| other 4xx, 5xx, I/O error, timeout, unreadable body | `FAILED` | `Provider request failed` |

`EMPTY` therefore means the provider answered that no data exists, `FAILED` means
the call itself failed, and the two are no longer confused. Messages are fixed
sentences, never raw provider text. `RATE_LIMITED` arises when the data-service
answers 429 for a provider rate limit (see the data-service error table) and from
the snapshot's own concurrency-queue timeout. The
technical section combines two calls (indicators and signal): data from either
gives `OK` with the other part null, so a failed half is hidden when the other
half has data and a 422 on the indicators call no longer fails the section; with
no data from either, the more severe outcome wins (`RATE_LIMITED`, `FAILED`,
`INSUFFICIENT_DATA`, `EMPTY`).

The circuit breaker is per section and shared across all symbols and requests:
3 provider-side failures open it for 60 seconds, during which that section reads
`STALE` for every symbol. Provider-side failures are `RATE_LIMITED` and `FAILED`
caused by a 5xx, I/O error, timeout, unreadable body or any other exception. A
`FAILED` caused by a 4xx other than 429 (for example 400 or 403 for one unknown
symbol) keeps the `FAILED` status but does not count, so one bad symbol cannot
disable the section for the others. `OK`, `EMPTY` and `INSUFFICIENT_DATA` never
count.

Behavior change: a failed data-service call now reads `FAILED` instead of `EMPTY`,
and a 422 (`INSUFFICIENT_DATA`) no longer counts toward the breaker. (The overall
status later gained `STALE`; see the `price` section note below.)
Decision record `docs/product/decisions/2026-10-26-provider-failure-status.md`.

**Watchlist research-snapshot `price` section status (2026-10-26).** The `price`
section status comes from how the newest price was obtained, not from whether a
price exists. Endpoint path, field names and the seven status strings are
unchanged; a `STALE` price section keeps its `data` (price, volume and the price's
own `timestamp`).

| Price lookup | Section status | Data | Section message |
|---|---|---|---|
| Provider returned a row for the symbol | `OK` | price | none |
| Stored price only, provider call threw | `STALE` | stored price | `Provider refresh failed; showing the last stored price` |
| Stored price only, provider returned nothing (or only other symbols) | `STALE` | stored price | `Provider returned no newer price; showing the last stored price` |
| No price, provider call threw | `FAILED` | null | `Provider request failed` |
| No price, provider returned nothing | `EMPTY` | null | `Provider returned no data` |

For `price`, `STALE` means a refresh was attempted and could not confirm the price
is current; no market-calendar logic applies, so a price that is current only
because the market is closed reads `STALE` when the provider returns nothing newer.
The per-row `overallStatus` is the worst section status in the order
`RATE_LIMITED`, `FAILED`, `STALE`, `INSUFFICIENT_DATA`, `OK`, `EMPTY`. Behavior
change (ruling R-1): `STALE` now takes part, so a row whose overall read `OK` (or
`EMPTY`) because of a `STALE` price, or of a section held `STALE` by an open circuit
breaker, now reads `STALE`; `STALE` ranks above `INSUFFICIENT_DATA`. The price
section has no circuit breaker. The "Sağlıklı" tile counts rows whose overall
status is `OK`, so rows with a `STALE` section no longer count as healthy. `OK` for
`price` means the provider returned at least one row for the symbol, even when the
stored price is newer than every returned row (the stored price is then shown); a
provider that serves old bars is not detected and reads `OK`. The detail panel
shows the price's own time ("Fiyat zamanı") beside the observation time.
Decision record `docs/product/decisions/2026-10-26-price-section-status.md`.

## Evidence Anchors

- `frontend/src/App.tsx`
- `frontend/src/api/client.ts`
- `backend/src/main/java/com/ozkaslibasar/financeproject/adapter/inbound/rest/`
- `backend/src/main/java/com/ozkaslibasar/financeproject/adapter/inbound/rest/GlobalExceptionHandler.java`
- `backend/src/main/java/com/ozkaslibasar/financeproject/adapter/inbound/rest/dto/AgentAnalysisResponseDto.java`
- `data-service/main.py`
- `data-service/app/routers/`
