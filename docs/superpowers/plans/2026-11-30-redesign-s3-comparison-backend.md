# UI Redesign v2 — Slice S3 Backend (Comparison, Correlation, Risk-Return, Heatmap, Benchmarks) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the five `Comparison` routes of the proposed UI redesign v2 contract. The Karşılaştırma screen (`frontend/src/components/compare/ComparePanels.tsx`, `CompareView.tsx`) and the Panel heatmap (`frontend/src/components/dashboard/ReturnsHeatmapPanel.tsx`) already call them and show "Veri alınamadı" today. Out of scope: `GET /benchmarks/{id}/allocation` is named in spec §3.2 but is not in the OpenAPI contract. With no benchmark source (UI2-Q8), the benchmark side of the sector panel stays "Veri alınamadı".

**Architecture:**
- `PortfolioReturnSeries` gains a `dailyReturns` method beside the untouched `monthlyReturns`. It reuses the same private helpers, so S1 and S3 compute time-weighted returns the same way.
- A framework-free `ComparisonCalculator` turns per-entity daily return series into metrics, correlations, risk-return points and heatmap cells. It has no ports and no clock.
- A framework-free use case, `ComparisonService`, is registered in `DomainConfig`. It parses refs, loads portfolios, transactions and price series through the existing ports and the S1 `PortfolioSnapshotReader.Loader`, fixes one anchor date and calls the calculator.
- A thin `ComparisonController` maps the results to DTOs. The optional per-currency risk-free rate comes from `ComparisonProperties`.

**Tech Stack:** Spring Boot 3.4.5, Java 17, JUnit 5, AssertJ, Mockito, `@WebMvcTest`; frontend Vitest + zod (test-only change). No migration, no Testcontainers.

**Spec:** `docs/spec/proposed/ui-redesign-v2.md` §1 X-1..X-9, §3.1 (heatmap row), §3.2 (metric definitions), §4 UI2-Q8, §5 S3. Contract: `docs/spec/proposed/ui-redesign-v2.openapi.yaml`, tag `Comparison`, schemas `Benchmark`, `ReturnsHeatmap`, `ComparisonMetrics`, `EntityMetrics`, `CorrelationMatrix`, `RiskReturn`, `Meta`, `Window`, `Fraction`, parameter `Period`. Wire authority for nullability: `frontend/src/api/redesign/schemas/comparison.ts` and `common.ts`. Decisions (binding): `docs/product/decisions/2026-11-30-redesign-s3-comparison.md`. Conventions: follow S1/S2 (`docs/superpowers/plans/2026-11-30-redesign-s2-risk-stops-backend.md`) unless this plan says otherwise.

## Global Constraints

- Branch `feat/redesign-s3-comparison` in worktree `C:\Users\basar\IdeaProjects\finance-project\.worktrees\redesign-s3`, based on `main` at `e732a6c`. Never commit to `main`.
- All paths are under `/api/v1` and additive only. No existing path, DTO field or record component changes. `monthlyReturns` and every S1/S2 test stay unchanged.
- Domain code (`domain/**`) is framework-free: no Spring, JPA or Jackson imports. Register domain services in `config/DomainConfig.java`. The controller only parses parameters, maps errors and maps DTOs.
- Single user: user id `"default"` (`PortfolioSnapshotReader.USER_ID`).
- **Wire conventions (same as S1):**
  - Every response carries `status`, `asOf` (ISO-8601 UTC), `currency` (nullable) and `notes`.
  - Fractions use scale 6 `HALF_UP`. `sharpe` and correlations use scale 4 `HALF_UP`.
  - Missing evidence is `null` plus a note, never `0`.
  - Every DTO field is always serialized, `null` included.
- No live provider in tests. Mock `PriceRefreshService` and the ports.
- Local commands must finish within 120 s. Backend: PowerShell from `backend/`, `node ../scripts/run-with-timeout.cjs 120000 .\mvnw.cmd -q test "-Dtest=<Classes>"`, targeted only. CI runs the full suite. Frontend: `node ../scripts/run-with-timeout.cjs 120000 npx vitest run <files>` from `frontend/`.
- Use Conventional Commits with scopes `backend`, `frontend`, `spec`. Every commit ends with `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Domain Semantics (binding; reasons are in the decision record)

### Refs, periods, windows

- `ComparableRef.parse(String)` accepts `ALL`, `PORTFOLIO:<id>` (id ≥ 1) and `BENCHMARK:<CODE>`, where the code is upper-cased and must match `[A-Z0-9]{1,16}`. Anything else throws `IllegalArgumentException("invalid ref <raw>")`. `toString()` returns the canonical wire form.
- A `refs` list (comma-separated, items trimmed) holds 1..10 entries, else `IllegalArgumentException("refs must contain 1 to 10 entries")`. Duplicates are kept in order.
- `ComparisonPeriod` is `1M`, `3M`, `6M` or `1Y`, default `1Y`. Any other value → `IllegalArgumentException("invalid period <raw>")`.
- `ReturnWindow` is one of `1D 1W 1M 3M 6M 1Y YTD`. The heatmap default is `1D,1W,1M,3M,1Y`. An unknown value → `IllegalArgumentException("invalid window <raw>")`.
- **Window start from anchor A:** `1D` A−1 day; `1W` A−7 days; `1M` `A.minusMonths(1)`; `3M`/`6M` likewise; `1Y` `A.minusYears(1)`; `YTD` `LocalDate.of(A.getYear() − 1, 12, 31)`. A window holds the daily returns dated in `(start, A]`. Periods map to the same starts.
- **Anchor A** is the newest close date across all symbols ever held by every portfolio entity in the request (`ALL` included). When there is none, every portfolio entity is `UNAVAILABLE` with the S1 unpriced notes, or `EMPTY` when nothing was ever held.
- **Correlation matrix** always uses the `1Y` window.

### Entities

- `PORTFOLIO:<id>`: the label is the portfolio name and the currency is its base. An unknown id throws `NoSuchElementException("Portfolio not found: <id>")`, which maps to 404.
- `ALL`: label `Toplam portföy`. It concatenates the transactions of every portfolio of the user. If the base currencies differ, the entity is `UNAVAILABLE` with the note `portfolios use different base currencies; no FX conversion`. No portfolios → `EMPTY`.
- `BENCHMARK:<CODE>`: the label is the code and the currency is `null`. Every value is `null`, the entity status is `UNAVAILABLE` and the note is `BENCHMARK:<CODE>: no benchmark series has an approved source (UI2-Q8)`.

### Daily return series (`PortfolioReturnSeries.dailyReturns`)

```java
record DailyReturnSeries(boolean heldEver, LocalDate firstHeldDate, TreeMap<LocalDate, BigDecimal> returns,
                         Instant asOf, List<String> notes) {}  // returns: value null = undefined that day
DailyReturnSeries dailyReturns(String base, List<PortfolioTransaction> transactions,
                               Map<String, PriceSeries> series, LocalDate from, Instant now);
```

- It uses the same dates, flows and `dailyReturn` formula as the `monthlyReturns` loop. A date gets an entry when something is held that day or the day before.
- `returns` holds only the dates after `from`, but `firstHeldDate` is the first date on which anything was held, whatever `from` is.
- The unpriced and no-close notes are collected for the returned dates only, with the same S1 strings.
- `asOf` follows the S1 `asOf` rule.
- `heldEver false` → empty map, `firstHeldDate null`.
- `PortfolioAnalyticsCalculator.dailyReturns(...)` delegates to it, as `monthlyReturns` does.

### Metrics per entity (window W of the period, n = number of entries in W, d = defined entries)

| Field | Rule | Null when |
|---|---|---|
| `periodReturn` | `Π(1 + r) − 1` | not covered (`firstHeldDate` after the W start), or any entry undefined, or `n = 0` |
| `volatility` | sample stdev (n−1) of the defined returns × √252 | `d < 20` |
| `sharpe` | `((1 + periodReturn)^(252/n) − 1 − rf) / volatility` | `periodReturn`, `volatility` or `rf` null, or `volatility = 0` |
| `maxDrawdown` | min over t of `W_t / peak_t − 1`, with `W_0 = 1` (≤ 0) | same as `periodReturn` |
| `beta` | always `null` | always |
| `bestDay` / `worstDay` | max / min of the defined returns | `d < 20` |
| `positiveDayRatio` | `count(r > 0) / d` | `d < 20` |

Notes, prefixed with the ref's wire form:
- `<ref>: history shorter than <period>`
- `<ref>: <k> daily return(s) undefined in the window`
- `<ref>: fewer than 20 daily returns`
- the series notes, as `<ref>: <note>`

Once per response:
- `beta needs a BIST 100 series, which has no approved source (UI2-Q8)` (metrics only)
- `no risk-free rate configured for <CCY>; Sharpe is null`, or `no common currency; Sharpe is null`

Entity status:
- `EMPTY`: `heldEver` is false.
- `AVAILABLE`: every field except `beta` is non-null, and `sharpe` is excused when `rf` is null.
- `UNAVAILABLE`: all of those are null.
- `PARTIAL`: otherwise.

### Response-level rules

- **Status.** All `EMPTY` → `EMPTY`. All `AVAILABLE` → `AVAILABLE`. None `AVAILABLE` or `PARTIAL` → `UNAVAILABLE`. Otherwise `PARTIAL`. The heatmap, correlation and risk-return statuses apply the same rule to their cells: a cell is "available" when non-null. A row or entity that is `EMPTY` counts as empty.
- **currency.** The common base of the portfolio entities, else `null`. When they differ, add the note `entities use different base currencies; each return is in its own currency`.
- **asOf.** The newest series `asOf` among the entities, else `clock.instant()`.
- **riskFreeRate / riskFreeSource.** The configured entry for `currency`, else both `null`.
- **correlation (metrics).** Pearson over the dates in W where both A and B have a defined return. Scale 4. `null` when there are fewer than 20 common days or either side has zero variance; add the note `correlation needs 20 common daily returns` in the first case.
- **better.** It is a `LinkedHashMap` with the keys in this order: `periodReturn, volatility, sharpe, maxDrawdown, beta, bestDay, worstDay, positiveDayRatio`. The values are `A`, `B` or `NONE` per decision 11, compared on the scaled wire values.
- **Correlation matrix.** `labels` are the entity labels in ref order. `matrix[i][j]` is the Pearson value over the 1Y window, using the same rule. The diagonal is `1.0000` when the entity has ≥ 20 defined returns, else `null`. It is also `null` when the series has zero variance, even with 20 or more returns, because Pearson is undefined there.
- **Risk-return.** One point per ref: `{ref, label, volatility, periodReturn}`, as in the metrics.
- **Heatmap.** `windows` echoes the requested windows in order. Each row is `{ref, label, values}`, and each value is the window's `periodReturn` rule (coverage plus no undefined entries).
- **Benchmarks.** `status UNAVAILABLE`, `currency null`, `items []`, notes `["no benchmark has an approved data source (UI2-Q8)"]`, `asOf = clock.instant()`.

### Risk-free configuration

- `ComparisonProperties` is a `@ConfigurationProperties("comparison")` record: `Map<String, RiskFree> riskFree`, with `RiskFree(BigDecimal rate, String source)`.
- Keys are upper-cased.
- A rate outside `[-1, 1]` or a blank source fails startup with `IllegalStateException`.
- Nothing is set in `application.yml`; add only a commented example line.
- The domain receives `Map<String, RiskFreeRate>`, with `record RiskFreeRate(BigDecimal annualRate, String source)` in `domain/model/comparison`.

## File Structure

All Java paths are under `backend/src/main/java/com/ozkaslibasar/financeproject/`. Tests mirror them.

| File | Responsibility |
|---|---|
| `domain/service/PortfolioReturnSeries.java`, `PortfolioAnalyticsCalculator.java` | add `dailyReturns` (S1 code otherwise untouched) |
| `domain/model/analytics/DailyReturnSeries.java` | series record |
| `domain/model/comparison/*.java` | `ComparableRef`, `ComparisonPeriod`, `ReturnWindow`, `RiskFreeRate`, `EntitySeries`, `EntityMetrics`, `Side`, `ComparisonMetricsResult`, `CorrelationMatrixResult`, `RiskReturnResult`, `ReturnsHeatmapResult`, `BenchmarksResult` |
| `domain/service/ComparisonCalculator.java` | pure math and status rules |
| `domain/service/ComparisonService.java` | use case |
| `config/ComparisonProperties.java`, `config/DomainConfig.java` | properties and bean wiring |
| `adapter/inbound/rest/ComparisonController.java`, `adapter/inbound/rest/dto/comparison/*.java` | HTTP and DTOs |
| `docs/contracts/fixtures/redesign-*.json` | one fixture per S3 response |

---

### Task 1: Daily return series

**Files:** modify `domain/service/PortfolioReturnSeries.java` and `PortfolioAnalyticsCalculator.java`; create `domain/model/analytics/DailyReturnSeries.java`; test `PortfolioReturnSeriesDailyTest.java` (or extend the existing S1 calculator test class, if `PortfolioReturnSeries` is only tested through it).

**Interfaces:** produces `DailyReturnSeries` and `PortfolioAnalyticsCalculator.dailyReturns(String base, List<PortfolioTransaction>, Map<String, PriceSeries>, LocalDate from, Instant now)` exactly as in Domain Semantics.

- [ ] **Step 1: Write failing tests.** Expected values are worked by hand. Base TRY, symbol `HS1` in TRY.
  - Buy 10 @ 100 on D1, closes D1 100, D2 110, D3 99, `from` = D0 → returns `{D1: 0, D2: 0.10, D3: −0.10}` (compare with `compareTo`), `firstHeldDate` D1.
  - Same, but also buy 10 @ 110 on D2 → the D2 return is `100 / 2100` (= 0.047619047…, flows are not performance), and D3 is −0.10.
  - `from` = D2 → only D3 in `returns`, `firstHeldDate` still D1.
  - A held symbol with an empty series → every held date maps to `null`, with the note `HS1: no price history`.
  - Never held (only a FEE transaction) → `heldEver false`, empty map.
  - Every existing `monthlyReturns` test still passes, unchanged.
- [ ] **Step 2:** Run red: `-Dtest=PortfolioReturnSeries*Test,PortfolioAnalytics*Test`. Implement (reuse `allDates`, `flows`, `value`, `dailyReturn`, `collectUnpriced`, `asOf`; do not restructure `monthlyReturns`). Run green.
- [ ] **Step 3:** Commit: `feat(backend): add daily time-weighted return series`.

### Task 2: Comparison model and calculator (pure)

**Files:** `domain/model/comparison/*`, `domain/service/ComparisonCalculator.java`, `ComparisonCalculatorTest.java`, `ComparableRefTest.java`.

**Interfaces:**
- Consumes `DailyReturnSeries` (Task 1).
- Produces:

```java
public record EntitySeries(ComparableRef ref, String label, String currency, DailyReturnSeries series,
                           AnalyticsStatus forcedStatus, List<String> notes) {} // series null for benchmark/mixed ALL
public enum Side { A, B, NONE }
// ComparisonCalculator (no ports, no clock):
ComparisonMetricsResult metrics(EntitySeries a, EntitySeries b, ComparisonPeriod period, LocalDate anchor,
                                Map<String, RiskFreeRate> riskFree, Instant now);
CorrelationMatrixResult correlation(List<EntitySeries> entities, LocalDate anchor, Instant now);
RiskReturnResult riskReturn(List<EntitySeries> entities, ComparisonPeriod period, LocalDate anchor, Instant now);
ReturnsHeatmapResult heatmap(List<EntitySeries> entities, List<ReturnWindow> windows, LocalDate anchor, Instant now);
```

Every result record carries `status, asOf, currency, notes` plus its body, mirroring the wire schema. `EntityMetrics` has `ref, label` and the eight nullable fields.

- [ ] **Step 1: Write failing tests** (values computed independently from the formulas; the anchor is the last test date):
  - **Ref parsing:** `ALL`; `PORTFOLIO:12`; `BENCHMARK:bist100` → `BENCHMARK:BIST100`; rejects `PORTFOLIO:0`, `PORTFOLIO:x`, `BENCHMARK:`, `BENCHMARK:TOO-LONG-CODE-12345`, `FOO`, and the empty string.
  - **Window starts:** for anchor 2026-03-31, `1M` → 2026-02-28, `YTD` → 2025-12-31, `1D` → 2026-03-30.
  - **20 alternating returns `+0.01, −0.01`, covered, rf 0** → `periodReturn −0.001000`, `volatility 0.162869`, `sharpe −0.0769`, `positiveDayRatio 0.500000`, `bestDay 0.010000`, `worstDay −0.010000`.
  - **20 returns `+0.02, −0.01` alternating, rf 0.05** → `periodReturn 0.102437`, `volatility 0.244304`, `sharpe 9.6891`, `maxDrawdown −0.010000`.
  - **Three returns `0.10, −0.20, 0.05`** → `periodReturn −0.076000`, `maxDrawdown −0.200000`. Volatility, best, worst and ratio are null (fewer than 20), with the note; status `PARTIAL`.
  - **Coverage:** `firstHeldDate` after the window start → `periodReturn`, `maxDrawdown` and `sharpe` null, with the note `PORTFOLIO:1: history shorter than 1Y`.
  - **Undefined day:** one null among 21 entries → the chained fields are null, volatility comes from the 20 defined returns, and the note `… 1 daily return(s) undefined in the window` appears.
  - **No rf for TRY** → Sharpe null, `riskFreeRate`/`riskFreeSource` null, the note, and the status is still `AVAILABLE`.
  - **Correlation:** B = A×2 → `1.0000`; A = `+0.02/−0.01` alternating against B = `0.01, 0, 0, 0.01` repeated → `0.0000`; a constant B → null; only 19 common days → null with the note.
  - **better:** every key present in order; volatility lower wins; a tie → `NONE`; a null side → `NONE`; `beta` → `NONE`.
  - **Benchmark entity** → all fields null, status `UNAVAILABLE`, the UI2-Q8 note; portfolio + benchmark → response `PARTIAL`.
  - **Currency:** two TRY portfolios → `TRY`; TRY + USD → `null` with the note, so Sharpe is null with `no common currency; Sharpe is null`.
  - **Matrix:** 2×2 with diagonal `1.0000`; an entity with fewer than 20 returns gets a null diagonal and null off-diagonal cells; status rules.
  - **Heatmap:** a value per window following the coverage and undefined rules; the windows are echoed; an `EMPTY` row (never held) gives null values and counts as empty.
  - **Response status:** each combination in the Response-level rules (all EMPTY, all AVAILABLE, none available or partial, mixed).
- [ ] **Step 2:** Run red: `-Dtest=ComparisonCalculatorTest,ComparableRefTest`. Implement: statistics in `double`, rounded once to the wire scale with `BigDecimal.valueOf(x).setScale(s, HALF_UP)`. Run green.
- [ ] **Step 3:** Commit: `feat(backend): add comparison metrics calculator`.

### Task 3: Use case and risk-free configuration

**Files:** `domain/service/ComparisonService.java`, `ComparisonServiceTest.java`, `config/ComparisonProperties.java`, `config/DomainConfig.java` (add `@EnableConfigurationProperties(ComparisonProperties.class)`, a `comparisonCalculator` bean with a no-argument constructor, and a `comparisonService` bean that maps `ComparisonProperties` to `Map<String, RiskFreeRate>`), `ComparisonPropertiesTest.java`, `backend/src/main/resources/application.yml` (commented example only).

**Interfaces:**

```java
public ComparisonService(PortfolioPort portfolioPort, PortfolioTransactionPort transactionPort,
                         PortfolioSnapshotReader reader, PortfolioAnalyticsCalculator analytics,
                         ComparisonCalculator calculator, Map<String, RiskFreeRate> riskFree, Clock clock);
public BenchmarksResult benchmarks();
public ComparisonMetricsResult metrics(String a, String b, String period);        // raw strings: the service parses
public CorrelationMatrixResult correlationMatrix(String refs);
public RiskReturnResult riskReturn(String refs, String period);
public ReturnsHeatmapResult heatmap(String refs, String windowsOrNull);
```

- [ ] **Step 1: Write failing tests** (mock the ports and `PriceRefreshService` behind a real `PortfolioSnapshotReader`, as `PortfolioRiskServiceTest` does):
  - Parameter errors (`IllegalArgumentException`, exact messages) are thrown before any port call.
  - An unknown portfolio → `NoSuchElementException`.
  - `ALL` concatenates the transactions of two TRY portfolios. Expected: one daily return that equals the combined book's (hand-computed with two buys on different days).
  - `ALL` with TRY + USD portfolios → `UNAVAILABLE` with the mixed-currency note.
  - The anchor is shared: portfolio A's newest close is D5 and B's is D4 → both windows end at D5.
  - One price fetch per symbol per request, even when two refs hold the same symbol (verify `getFreshHistory` call counts).
  - `PriceRefreshService` throwing → that symbol is unpriced and its days are undefined (no exception escapes).
  - The range is `2y` for `1Y` and for the matrix, and `3mo`… per `rangeCovering(months + 1)` for the other periods.
  - Risk-free: the `TRY` entry is used for a TRY response; with no entry, the note appears.
  - Properties: a rate of 1.5 or a blank source fails binding validation; keys are upper-cased.
- [ ] **Step 2:** Run red: `-Dtest=ComparisonServiceTest,ComparisonPropertiesTest`. Implement. Run green, and run `-Dtest=PortfolioAnalytics*Test,PortfolioRisk*Test` to confirm that S1 and S2 are unaffected.
- [ ] **Step 3:** Commit: `feat(backend): add comparison use case and risk-free rate settings`.

### Task 4: REST controller, DTOs and contract fixtures

**Files:** `adapter/inbound/rest/ComparisonController.java`, `adapter/inbound/rest/dto/comparison/*.java`, `ComparisonControllerTest.java` (`@WebMvcTest`), and these fixtures:
- `docs/contracts/fixtures/redesign-benchmarks.json`
- `redesign-returns-heatmap.json`
- `redesign-comparison-metrics.json`
- `redesign-correlation-matrix.json`
- `redesign-risk-return.json`

Also add their rows to `docs/contracts/fixtures/README.md`.

Routes: `GET /api/v1/benchmarks`, `/api/v1/returns/heatmap?refs=&windows=`, `/api/v1/comparison/metrics?a=&b=&period=`, `/api/v1/comparison/correlation-matrix?refs=`, `/api/v1/comparison/risk-return?refs=&period=`.

- [ ] **Step 1: Write failing tests.**
  - Each route returns 200, and the body matches its fixture via `ContractFixtures.assertSameShape(...)`.
  - `better` serializes as an object keyed by metric name.
  - 400 with the standard error body: an invalid ref, 11 refs, an invalid period, an invalid window, and a missing `a`/`refs`.
  - 404 for an unknown portfolio.
  - Routes must not collide with the existing `/portfolio/performance/comparison`; include one test that it still resolves to `PortfolioDashboardController`.
- [ ] **Step 2: Fixtures.** Every array is non-empty and every nullable object is non-null (README rule). Use hand-made values, `currency "TRY"` and an ISO `asOf`. `better` has all eight keys.
  - The benchmarks fixture is the one place where a non-empty `items` element must be invented for shape: `{code: "BIST100", name: "BIST 100", kind: "INDEX", currency: "TRY", source: "stub"}`. The README row says it is shape-only and that the live answer is `UNAVAILABLE` with `items []`.
- [ ] **Step 3:** Run green: `-Dtest=ComparisonControllerTest,PortfolioAnalyticsControllerTest,PortfolioDashboardContractTest`.
- [ ] **Step 4:** Commit: `feat(backend): expose redesign S3 comparison endpoints`.

### Task 5: Frontend contract test against the shared fixtures

**Files:** `frontend/src/api/redesign/redesign.contract.test.ts`.

- [ ] **Step 1:** Add one `it` per new fixture in the style of the S1/S2 cases: `BenchmarkListSchema`, `ReturnsHeatmapSchema`, `ComparisonMetricsSchema`, `CorrelationMatrixSchema`, `RiskReturnSchema`, each `.strict().parse(loadContractFixture(...))`.
- [ ] **Step 2:** Run `npx vitest run src/api/redesign/redesign.contract.test.ts src/api/contract.test.ts`, then `npm run lint`, `npm run test:coverage` and `npm run build`, each through the 120 s wrapper. If a schema fails, the backend fixture or DTO is wrong: report it, and do not change the zod schemas.
- [ ] **Step 3:** Commit: `test(frontend): pin redesign S3 fixtures to the zod schemas`.

### Task 6: Promote S3 into the current-system spec

**Files:**
- `docs/spec/current-system/contracts.md`: the five routes, parameters, status codes and note strings.
- `docs/spec/current-system/domain-and-data.md`: daily TWR series, metric formulas, coverage and minimum-sample rules, anchor, `ALL`.
- `docs/spec/current-system/operations.md`: the `comparison.risk-free.*` properties.
- `docs/spec/proposed/ui-redesign-v2.md` §5: mark the S3 row "Implemented (2026-11-30; benchmarks, beta and Sharpe without a configured rate stay unavailable)".
- `docs/product/decisions/2026-11-30-redesign-s3-comparison.md`: set the state to implemented and append any implementation rulings.

- [ ] **Step 1:** Write from the merged code. Copy note strings exactly, and do not describe behavior the code does not have.
- [ ] **Step 2:** Commit: `docs(spec): promote redesign S3 comparison to current system`.

## Review Focus

- **Two refs share a symbol** (for example `ALL` and one of its portfolios): one fetch per symbol, and both entities see the same closes. Task 3 has the call-count test.
- **A portfolio that was fully sold and later re-bought inside the window**: the days with nothing held have no entry, and the chained return skips them as cash at zero return. Add to Task 1 a test with a buy, a full sell, then a buy two days later, and assert there are no entries for the flat days.
- **Same-day buy and sell across two portfolios inside `ALL`**: the combined ledger must not throw. Add to Task 3: portfolio 1 sells its whole `HS1` position on D3 while portfolio 2 buys `HS1` on D3, and `ALL` returns a defined D3 return.
- **The anchor falls on a weekend trade date** (a trade dated Saturday after Friday's close): the anchor is the newest *close* date, not a trade date. Add to Task 3: a trade after the last close does not move the anchor.
- **A request whose only portfolio holds nothing priced** (all series empty): every value is null, the status is `UNAVAILABLE`, and the S1 unpriced notes appear. No division by zero and no exception. Add to Task 2: a `PORTFOLIO` entity whose returns are all undefined.
