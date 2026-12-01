# HTTP Contract Fixtures

Each JSON file is a representative Spring `/api/v1` response body shared by the
backend and frontend test suites. Values are test data derived by hand from the
stub scenarios in the backend contract tests; they are not market data and
must never be served to users.

- Backend: `ContractFixtures.assertSameShape` compares the serialized field-path
  set of a real controller response with the fixture (values are ignored, `null`
  is a leaf).
- Frontend: `src/api/contract.test.ts` parses every fixture with a strict zod
  schema that mirrors the TypeScript type in `src/api/client.ts`.

This detects drift between a fixture and the backend response shape, and between a
fixture and the frontend zod schema. The zod schema is hand-mirrored and must be kept
in sync with `src/api/client.ts` by hand; a TypeScript-only interface rename in
`client.ts` is not detected (test files are excluded from `tsc`).
Object-valued maps such as `assetTypeWeights` are compared by their keys, so the `COMPLETE` and `PARTIAL` state
fixtures each pin their own key set.
To add a fixture: write the JSON with every array non-empty and every object
non-null, add a backend shape test for the endpoint, and add a frontend schema test.

| Fixture | Endpoint |
|---|---|
| `portfolio-summary.json` | `GET /portfolio/summary` (`pricingStatus`: worst price status of its positions, `null` without positions; `pricingComplete` is not made false by `STALE`) |
| `portfolio-performance.json` | `GET /portfolio/performance?period=&benchmark=` |
| `portfolio-enriched-positions.json` | `GET /portfolio/positions/enriched` (`priceAsOf` ISO instant and `priceStatus` `OK`; a position without a price has `priceAsOf` `null` and status `FAILED` or `EMPTY`, covered by controller tests. `GET /portfolio/positions/performance` and `GET /prices/{symbol}/latest` carry the same two fields and are pinned by controller tests, without a fixture) |
| `portfolio-transactions.json` | `GET /portfolios/{portfolioId}/transactions` |
| `portfolio-import-batch.json` | `POST/GET /portfolios/{portfolioId}/imports[...]`, `POST .../imports/{batchId}/accept` |
| `portfolio-state-complete.json` | `POST /portfolios/{portfolioId}/states`, `GET .../states/{version}` (`COMPLETE`, weights present) |
| `portfolio-state-partial.json` | Same routes, `PARTIAL`: null price, price date, market value and weight; `assetTypeWeights` is `{}` |
| `error-response.json` | Any Spring 4xx/5xx handled by `GlobalExceptionHandler` |
| `smart-report.json` | `GET /reports/smart/{symbol}`: nullable `sectionStatus` with an `EMPTY` component and a null reason (frontend: schema-only test in `contract.test.ts`; `client.ts` type is the next change) |
| `agent-analysis.json` | `GET /agent-analysis/{ticker}`, `OK` status: `decision_status` `{status: "OK", reason: null}` with decision and confidence (frontend: schema-only test in `contract.test.ts`) |
| `agent-analysis-failed.json` | Same route, `FAILED` status: `decision` and `confidence` are `null`, `decision_status.reason` carries the data-service reason code, `portfolio_manager_reasoning` is still returned (a `null` `decision_status` means unknown and is covered by a controller test) |
| `journal-trade.json` | One element of `GET /journal/trades` `content[]` (also `POST`/`PUT` bodies): an open trade priced from a stored price (`priceStatus` `STALE`, `priceAsOf` ISO instant). A closed trade has the same shape with `closedAt` set, `status` `CLOSED` and `priceAsOf`/`priceStatus` both `null`; `POST`/`PUT` responses also carry both `null` (frontend: schema-only test in `contract.test.ts`) |
| `redesign-portfolio-overview.json` | `GET /portfolios/overview` (redesign S1; `market` is omitted when null; `aggregate.criticalRiskCount` is the number of portfolios with a breached stop loss and is present since S2, except on the `UNAVAILABLE` answer to a `market` or `riskLevel` filter, where it is omitted; card `riskScore`/`riskLevel` stay `null` until the risk score is confirmed, UI2-Q6) |
| `redesign-portfolio-pin.json` | `PUT /portfolios/{portfolioId}/pin` |
| `redesign-portfolio-summary.json` | `GET /portfolios/{portfolioId}/summary` (`cash` is always `null`: the ledger does not model cash) |
| `redesign-portfolio-allocation.json` | `GET /portfolios/{portfolioId}/allocation?by=HOLDING|SECTOR` |
| `redesign-portfolio-gains.json` | `GET /portfolios/{portfolioId}/gains` |
| `redesign-portfolio-monthly-returns.json` | `GET /portfolios/{portfolioId}/monthly-returns?months=` |
| `redesign-portfolio-holdings-analysis.json` | `GET /portfolios/{portfolioId}/holdings/analysis?sort=` (`cashWeight` is always `null`) |
| `redesign-portfolio-composition-history.json` | `GET /portfolios/{portfolioId}/composition-history?months=&top=` (a `null` value means no valuation at that date) |
| `redesign-stop-levels.json` | `GET /portfolios/{portfolioId}/stop-levels`, `GET /stop-levels/upcoming?pinned=&limit=` (redesign S2; one item per stored level, nearest first; an unpriced holding has `price` and `distance` `null` with status `NA`; `currency` is `null` when the portfolios of `upcoming` use different base currencies) |
| `redesign-stop-level.json` | `PUT /portfolios/{portfolioId}/positions/{symbol}/stop-levels` (the stop-loss item, else the take-profit item) |
| `redesign-risk-alerts.json` | `GET /portfolios/{portfolioId}/risk-alerts?severity=` (`riskScore` and `riskLevel` are `null` until UI2-Q6 is answered; `symbol`, `observed` and `limit` are `null` for rules without such a value; `skipped` lists rules that could not be evaluated, never as a pass) |
| `redesign-target-weights.json` | `GET`/`PUT /portfolios/{portfolioId}/target-weights` (`isDefault` is true while the default policy supplies the targets) |
| `redesign-rebalance-suggestions.json` | `GET /portfolios/{portfolioId}/rebalance-suggestions?thresholdPp=` (the `CASH` row has `null` `current`, `gapPp`, `direction` and `notionalToClose`; `notionalToClose` is `null` for direction `NONE`) |
| `redesign-benchmarks.json` | `GET /benchmarks` (redesign S3; shape-only: the `items` element is invented to pin the item fields, because the live answer is `UNAVAILABLE` with `items` `[]` while no benchmark has an approved data source (UI2-Q8); the response carries exactly `status`, `asOf` and `items`) |
| `redesign-returns-heatmap.json` | `GET /returns/heatmap?refs=&windows=` (redesign S3; `windows` echoes the request, default `1D,1W,1M,3M,1Y`; every row has one value per window, in window order; a window without enough history or with an undefined day is `null`) |
| `redesign-comparison-metrics.json` | `GET /comparison/metrics?a=&b=&period=` (redesign S3; `period` defaults to `1Y`; `better` is an object with all eight metric keys in the order `periodReturn`, `volatility`, `sharpe`, `maxDrawdown`, `beta`, `bestDay`, `worstDay`, `positiveDayRatio`, each `A`, `B` or `NONE`; `correlation` is `null` without 20 common daily returns, and any metric without enough evidence is `null`) |
| `redesign-correlation-matrix.json` | `GET /comparison/correlation-matrix?refs=` (redesign S3; square matrix aligned with `labels`, diagonal `1` except a zero-variance series or one with fewer than 20 daily returns, whose diagonal is `null`; a cell without evidence is `null`) |
| `redesign-risk-return.json` | `GET /comparison/risk-return?refs=&period=` (redesign S3; one point per requested ref in request order; `period` defaults to `1Y`; `volatility` and `periodReturn` are `null` when unknown) |
