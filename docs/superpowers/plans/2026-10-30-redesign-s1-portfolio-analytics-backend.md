# UI Redesign v2 — Slice S1 Backend (Portfolio Analytics) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the eight S1 endpoints of the proposed UI redesign v2 contract so the Panel and Portföylerim screens, which already call them, show real ledger-derived analytics instead of "Veri alınamadı".

**Architecture:** A framework-free domain calculator (`PortfolioAnalyticsCalculator`) turns ledger holdings, transactions and daily close series into result records. A framework-free use case (`PortfolioAnalyticsService`, registered in `DomainConfig`) loads inputs through existing ports (`PortfolioPort`, `PortfolioTransactionPort`, `PortfolioLedgerService`, `PriceRefreshService`, `AssetMetadataPort`) plus one new port (`PortfolioPinPort`). A thin controller (`PortfolioAnalyticsController`) maps results to response DTOs. Pin state is one new column added by migration `V13`.

**Tech Stack:** Spring Boot 3.4.5, Java 17, JUnit 5, AssertJ, Mockito, `@WebMvcTest`, Flyway, PostgreSQL; frontend Vitest + zod (test-only change).

**Spec:** `docs/spec/proposed/ui-redesign-v2.md` (§1 X-1..X-8, §3.1, §3.7, §5 S1) and `docs/spec/proposed/ui-redesign-v2.openapi.yaml` (paths `/portfolios/overview` … `/portfolios/{portfolioId}/composition-history`, schemas `Meta`, `PortfolioCard`, `PortfolioOverview`, `PortfolioSummary`, `Allocation`, `Gains`, `MonthlyReturns`, `HoldingRow`, `HoldingsAnalysis`, `CompositionHistory`). Decision: `docs/product/decisions/2026-10-29-ui-redesign-v2.md`. The frontend zod schemas in `frontend/src/api/redesign/schemas/portfolioAnalytics.ts` and `common.ts` are the wire authority for nullability.

## Global Constraints

- Branch `feat/redesign-s1-portfolio-analytics` in worktree `.worktrees/redesign-s1` (already created off `origin/main`). Never commit to `main`.
- All paths under `/api/v1`, additive only. No existing path, DTO field or record component changes. `Portfolio` record stays untouched (pin state lives behind its own port).
- Applied Flyway migrations are immutable; the new one is `backend/src/main/resources/db/migration/V13__portfolio_pin.sql`.
- Domain code (`domain/**`) is framework-free (no Spring, JPA or Jackson imports); domain services are registered in `config/DomainConfig.java`. Controller stays thin: parameter validation, 404 mapping, DTO mapping only.
- Single user: every lookup uses user id `"default"` like the existing controllers (`PortfolioManagementController.DEFAULT_USER`).
- **Wire conventions (binding):**
  - Every response carries `status` (`AVAILABLE` | `PARTIAL` | `EMPTY` | `UNAVAILABLE`), `asOf` (ISO-8601 UTC instant string), `currency` (portfolio `baseCurrency`, 3 letters) and `notes` (array of strings, possibly empty).
  - **Fractions are ratios**: `0.25` = 25 %. Never ×100. Exception: `weightDelta1M` is in percentage points (`2.5` = 2.5 pp).
  - Fractions are rounded to 6 decimal places, money to 4, both `RoundingMode.HALF_UP`; serialize as JSON numbers.
  - Missing evidence is `null` (or an empty list) plus a status and a note — never `0`, a cost-based value, or an estimate.
  - Fields that the zod schema marks `.optional()` but not `.nullable()` must never be serialized as `null`: `PortfolioCard.market`, `aggregate.criticalRiskCount`. Annotate those two with `@JsonInclude(JsonInclude.Include.NON_NULL)` on the DTO component.
- Never call live providers from tests; ports and `PriceRefreshService` are mocked or stubbed.
- Local commands ≤ 120 s. Backend: PowerShell from `backend/`: `node ../scripts/run-with-timeout.cjs 120000 .\mvnw.cmd -q test "-Dtest=<Classes>"` (targeted only; the full suite is CI's gate). Frontend: `node ../scripts/run-with-timeout.cjs 120000 npx vitest run <files>` from `frontend/`.
- Conventional Commits, scopes `db`, `backend`, `frontend`, `spec`; every commit ends with `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Domain Semantics (binding; recorded as rulings in Task 8)

- **Valuation inputs.** For each symbol, the daily close series is `PriceRefreshService.getFreshHistory(symbol, "1d", range)` converted to `TreeMap<LocalDate, BigDecimal>` (date = `timestamp().toLocalDate()`, value = `close()`); an exception from the service is treated as an empty series. `price` = last close in the series; `previousClose` = the close before it; `priceDate` = its date. One fetch per distinct symbol per request (cache in a local map). Range: the smallest of `3mo`, `6mo`, `1y`, `2y`, `5y` covering the requested window plus one month (summary/allocation/gains/holdings use `3mo`; overview uses `3mo`).
- **Currency.** No FX conversion. A holding is *priced* only when its series is non-empty **and** `holding.currency()` equals the portfolio `baseCurrency` (case-insensitive). Otherwise it is *unpriced*; the note is `"<SYMBOL>: no price history"` or `"<SYMBOL>: currency <CCY> differs from base <BASE>; no FX conversion"`.
- **Cash.** The ledger does not model portfolio cash (`domain-and-data.md`). `cash` is always `null`, `cashWeight` is always `null`, no `CASH` allocation slice is emitted, and every response that would include cash adds the note `"cash is not modelled by the ledger"`.
- **Status for snapshot responses** (summary, allocation, gains, holdings analysis, card): no open holdings → `EMPTY`; all holdings priced → `AVAILABLE`; some priced → `PARTIAL`; none priced → `UNAVAILABLE`.
- **Totals when pricing is incomplete.** `value`, `total`, `dayChange`, `dayChangePct`, `unrealizedPnl`, `unrealizedPnlPct`, `net` are `null` unless **every** holding is priced (same rule as the existing `sumIfComplete`). Per-item values of priced holdings are still returned; every `weight` is `null` when the total is `null`.
- **Figures.** `value_i = quantity × price`; `dayChange = Σ quantity × (price − previousClose)` (null when any holding lacks a previous close); `dayChangePct = dayChange / (value − dayChange)`; `unrealizedPnl = Σ (value_i − costBasis_i)`; `unrealizedPnlPct = unrealizedPnl / Σ costBasis_i`; `pnl_i = value_i − costBasis_i`, `pnlPct_i = pnl_i / costBasis_i` (null when cost basis is 0); `weight_i = value_i / total`.
- **Realized P&L YTD** (ledger average-cost rule, unchanged): `Σ realizedPnl(calculatePositions(all active transactions)) − Σ realizedPnl(calculatePositions(transactions with tradeDate < Jan 1 of the current UTC year))`.
- **Window returns** (`return1D/1W/1M`) are instrument price returns: `price / reference − 1`, where reference for 1D is `previousClose`, for 1W the floor close at `priceDate − 7 days`, for 1M the floor close at `priceDate − 1 month`; null when no reference.
- **weightDelta1M** = `(weight_now − weight_then) × 100`, where `weight_then` uses holdings as of `priceDate − 1 month` (`PortfolioLedgerService.calculateHoldingsByDate`) valued with floor closes at that date; null when either side is unavailable (any holding unpriced at either date, or the symbol was not held then → weight_then = 0 is valid only if the portfolio total then is non-null).
- **Daily valuation series** (monthly returns, composition): dates = union of all close dates of symbols held during the window, ascending, restricted to the window. `V_d = Σ held_qty(d) × close(d)`, where `close(d)` is the floor close on or before `d` within the fetched series (carry-forward) and `held_qty(d)` comes from `calculateHoldingsByDate`. `V_d` is null if any held symbol is unpriced at `d` (no floor close, or currency ≠ base).
- **Time-weighted daily return (sleeve TWR).** Flows on day `d` in base currency: inflows `I_d = Σ BUY (quantity × price + fee) × fxRateToBase + Σ FEE fee × fxRateToBase`; outflows `O_d = Σ SELL (quantity × price − fee) × fxRateToBase + Σ DIVIDEND price × fxRateToBase`. Inflows are applied at the start of the day, outflows at the end: `r_d = (V_d + O_d − V_{d−1} − I_d) / (V_{d−1} + I_d)` with `V_{d−1} = 0` before the first holding; `r_d` is null when `V_d` or `V_{d−1}` (when held) is null or the denominator ≤ 0. Days with no holdings and no flows contribute nothing.
- **Monthly returns.** Month `m` (format `yyyy-MM`) return = `Π(1 + r_d) − 1` over that month's days; null when any `r_d` in the month is null or the portfolio held nothing that month. Window = the `months` months ending with the month of the last available close date. `positiveMonths` = count of non-null > 0; `best`/`worst` = max/min non-null (`{month, value}`), null when none. Status: no transactions → `EMPTY`; all months non-null → `AVAILABLE`; some → `PARTIAL`; none → `UNAVAILABLE`.
- **Composition history.** Sample dates = the last available date of each ISO week in the window (`months` back from the last available close date). For each currently held symbol ranked by latest value (descending, ties by symbol), the top `top` symbols get their own series; all other symbols held at any sample date are summed into `OTHERS` (emitted only when such symbols exist). Per date: not held → `0`; held and priced → `quantity × floor close`; held and unpriced → `null`; `OTHERS` is `null` if any member is `null`. Status: no holdings ever in the window → `EMPTY`; no nulls → `AVAILABLE`; some nulls → `PARTIAL`; every value null → `UNAVAILABLE`.
- **Sector.** From `AssetMetadataPort.fetchMetadata(symbol)` (`sector`, `name`); an exception or empty result → sector `null`. Sector slices group by sector; holdings without a sector go to key `UNCLASSIFIED`, label `Sınıflandırılmamış`. HOLDING slices use key = label = symbol. `limitWeight` = `0.45` for `SECTOR`, `0.25` for `HOLDING` (rule set §3.7). Slices sorted by value descending, null values last, ties by key.
- **asOf.** `PriceHistory.timestampAsInstant()` of the newest close used (carried as `PriceSeries.lastObservedAt`); when no price was used, the request instant (`Instant.now()` from an injected `Clock`).
- **Overview.** Portfolios from `PortfolioPort.findByUserId("default")`. Order: pinned first, then `portfolioId` ascending. Filters: `pinned=true` keeps pinned only. `market`: `ALL` (default) applies no filter; `BIST`/`US` → `status UNAVAILABLE`, `items: []`, `total: 0`, note `"market scope needs instrument identity, which has no source yet (OQ-2)"` — never a symbol-suffix guess. `riskLevel` given → `UNAVAILABLE`, empty items, note `"risk levels arrive with slice S2"`. Paging: `limit` 1..200 (default 50), `offset` ≥ 0, else 400. `total` = matching portfolio count before paging. Card: `positionCount` = open holdings; `value`/`dayChange`/`dayChangePct` as in summary; `returnPct` = `unrealizedPnlPct`; `riskScore`/`riskLevel` `null`; `market` omitted; `pricingComplete`. `aggregate` covers all matching portfolios (not just the page): `portfolioCount`, `value`/`dayChange` = sum when every matching portfolio's value is non-null else null, `dayChangePct` = `dayChange / (value − dayChange)`; `criticalRiskCount` omitted. Overview `currency`: the common base currency when all matching portfolios share one, else `null` and aggregate `value`/`dayChange`/`dayChangePct` null with note `"portfolios use different base currencies; no FX conversion"`. Overview status: no portfolios → `EMPTY`; else the worst card status by order `UNAVAILABLE` > `PARTIAL` > `AVAILABLE`, where `EMPTY` cards count as `AVAILABLE`.
- **Pin.** `PUT /portfolios/{id}/pin` body `{"pinned": true|false}` (missing `pinned` → 400); unknown portfolio → 404 with the standard error body; returns `{"portfolioId", "pinned"}`. Idempotent.

## File Structure

| File | Responsibility |
|---|---|
| `backend/src/main/resources/db/migration/V13__portfolio_pin.sql` | `pinned` column |
| `domain/port/outbound/PortfolioPinPort.java` | read/write pin state |
| `adapter/outbound/persistence/PortfolioPinRepositoryAdapter.java` | JPA/JDBC implementation |
| `domain/model/analytics/*.java` | result records (`ValuedHolding`, `PortfolioSnapshot`, `AllocationResult`, `GainsResult`, `HoldingsAnalysisResult`, `MonthlyReturnsResult`, `CompositionResult`, `OverviewResult`, `AnalyticsStatus`) |
| `domain/service/PortfolioAnalyticsCalculator.java` | pure math (no ports) |
| `domain/service/PortfolioAnalyticsService.java` | loads inputs via ports, calls calculator |
| `adapter/inbound/rest/PortfolioAnalyticsController.java` + `adapter/inbound/rest/dto/analytics/*.java` | HTTP + DTO mapping |
| `docs/contracts/fixtures/redesign-*.json` | one fixture per S1 response |

(All Java paths are under `backend/src/main/java/com/ozkaslibasar/financeproject/`; tests mirror them under `backend/src/test/java/...`.)

---

### Task 1: Pin persistence

**Files:**
- Create: `backend/src/main/resources/db/migration/V13__portfolio_pin.sql`
- Create: `domain/port/outbound/PortfolioPinPort.java`
- Create: `adapter/outbound/persistence/PortfolioPinRepositoryAdapter.java`
- Modify: `adapter/outbound/persistence/entity/PortfolioEntity.java` (map the new column, default `false`) — only if the adapter uses the entity; a `JdbcTemplate`/native-query adapter that leaves the entity untouched is preferred if the entity is shared widely.
- Test: `adapter/outbound/persistence/PortfolioPinRepositoryAdapterTest.java`

**Interfaces produced:**
```java
public interface PortfolioPinPort {
    /** Ids of the user's pinned portfolios. */
    Set<Long> findPinnedIds(String userId);
    /** Sets the pin flag; returns false when the portfolio does not exist for the user. */
    boolean setPinned(Long portfolioId, String userId, boolean pinned);
}
```

- [ ] **Step 1:** Migration: `ALTER TABLE portfolios ADD COLUMN pinned BOOLEAN NOT NULL DEFAULT FALSE;` (check the table/column naming in `V3__portfolio_transaction_ledger.sql` first; the user column there is the one `PortfolioRepositoryAdapter` filters on).
- [ ] **Step 2:** Write the adapter test first. Follow the persistence-test style already used for `PortfolioRepositoryAdapter` (look for its test; if it is a Testcontainers/`@DataJpaTest` test, mirror it; if persistence adapters are only unit-tested with mocked JPA repositories, do the same). Cases: set then read pinned ids; unpin removes the id; unknown id returns `false` and changes nothing; another user's portfolio returns `false`.
- [ ] **Step 3:** Run it, see it fail; implement; run it green. If the test needs Docker and Docker is unavailable, say so in the report and rely on a unit test of the query wiring.
- [ ] **Step 4:** Commit: `feat(db): add portfolio pin flag and pin port`.

### Task 2: Analytics result records and snapshot calculations

**Files:**
- Create: `domain/model/analytics/` records (names in File Structure; shape them after the response DTOs but in domain terms, `BigDecimal` for money/fractions, `List`/`Map` immutable copies).
- Create: `domain/service/PortfolioAnalyticsCalculator.java`
- Test: `domain/service/PortfolioAnalyticsCalculatorSnapshotTest.java`

**Interface produced (calculator inputs are plain data):**
```java
public record PriceSeries(String symbol, String currency, TreeMap<LocalDate, BigDecimal> closes, Instant lastObservedAt) {}
public record AssetInfo(String name, String sector) {}   // nullable fields

PortfolioSnapshot snapshot(String baseCurrency, List<PortfolioHolding> holdings,
                           Map<String, PriceSeries> series, Instant now);
AllocationResult allocation(PortfolioSnapshot snapshot, AllocationBy by, Map<String, AssetInfo> info);
GainsResult gains(PortfolioSnapshot snapshot);
HoldingsAnalysisResult holdingsAnalysis(PortfolioSnapshot snapshot,
                                        List<PortfolioHolding> holdingsOneMonthAgo,
                                        Map<String, AssetInfo> info, HoldingsSort sort);
BigDecimal realizedPnlYtd(List<PortfolioTransaction> transactions, LocalDate today, PortfolioLedgerService ledger);
```
(`PortfolioSnapshot` carries status, notes, asOf, currency, per-holding `ValuedHolding`s with price/previousClose/priceDate/value/pnl, and the totals. Put `PriceSeries`/`AssetInfo` in `domain/model/analytics/`. `PortfolioLedgerService` is a domain service and may be passed in or injected into the calculator's constructor — choose constructor injection.)

- [ ] **Step 1: Failing tests** covering every snapshot rule in Domain Semantics: all priced (AVAILABLE, exact totals, fractions as ratios at scale 6); one symbol without series (PARTIAL, totals null, priced item values kept, weights null, note text exact); one symbol in another currency (PARTIAL, currency note text exact); none priced (UNAVAILABLE); no holdings (EMPTY); dayChange null when a series has one close; `pnlPct` null at zero cost basis; allocation by SECTOR groups and `UNCLASSIFIED`/`Sınıflandırılmamış`, `limitWeight` 0.45/0.25, sort order; no `CASH` slice and the cash note present; gains `winners`/`losers` counting priced items only and `net` null when incomplete; holdings analysis window returns (1D/1W/1M with floor references), `weightDelta1M` in percentage points, sort `WEIGHT` (desc, nulls last), `DAY_CHANGE` (by `return1D` desc), `PNL` (by `pnl` desc); realized YTD across a year boundary (a SELL last year and a SELL + DIVIDEND this year → only this year's realized).
- [ ] **Step 2:** Run (`-Dtest=PortfolioAnalyticsCalculatorSnapshotTest`), see failures.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run green.
- [ ] **Step 5:** Commit: `feat(backend): add portfolio snapshot analytics calculator`.

### Task 3: Time-series calculations (TWR monthly returns, composition history)

**Files:**
- Modify: `domain/service/PortfolioAnalyticsCalculator.java`
- Test: `domain/service/PortfolioAnalyticsCalculatorSeriesTest.java`

**Interface produced:**
```java
MonthlyReturnsResult monthlyReturns(String baseCurrency, List<PortfolioTransaction> transactions,
                                    Map<String, PriceSeries> series, int months, Instant now);
CompositionResult compositionHistory(String baseCurrency, List<PortfolioTransaction> transactions,
                                     Map<String, PriceSeries> series, int months, int top, Instant now);
```

- [ ] **Step 1: Failing tests** with hand-computed expectations: single BUY then price moves (month return = price change, start-of-day inflow); a second BUY mid-month does not count as performance; a full SELL at a price above the previous close gives the correct day return (outflow at end of day, no blow-up); a DIVIDEND counts as return; a standalone FEE lowers return; a month with a missing close for a held symbol → null and status PARTIAL; months with no holdings → null; `best`/`worst`/`positiveMonths`; no transactions → EMPTY. Composition: weekly sampling picks the last available date of each ISO week; top-N ranking and `OTHERS` sum; not-held = 0, held-unpriced = null, `OTHERS` null when a member is null; `OTHERS` absent when ≤ `top` symbols; currency mismatch → null values.
- [ ] **Step 2:** Run, see failures. **Step 3:** Implement. **Step 4:** Run green (both calculator test classes).
- [ ] **Step 5:** Commit: `feat(backend): add time-weighted monthly returns and composition history`.

### Task 4: Analytics use case

**Files:**
- Create: `domain/service/PortfolioAnalyticsService.java`
- Modify: `config/DomainConfig.java` (register calculator and service as beans; provide a `Clock` bean only if none exists — search first; use `Clock.systemUTC()`)
- Test: `domain/service/PortfolioAnalyticsServiceTest.java` (Mockito mocks for ports and `PriceRefreshService`)

**Interface produced (all throw `NoSuchElementException` for an unknown portfolio):**
```java
OverviewResult overview(MarketScope market, Boolean pinnedOnly, RiskLevelFilter riskLevel, int limit, int offset);
PinResult setPinned(long portfolioId, boolean pinned);
PortfolioSnapshot summary(long portfolioId);              // includes realizedPnlYtd
AllocationResult allocation(long portfolioId, AllocationBy by);
GainsResult gains(long portfolioId);
MonthlyReturnsResult monthlyReturns(long portfolioId, int months);
HoldingsAnalysisResult holdingsAnalysis(long portfolioId, HoldingsSort sort);
CompositionResult compositionHistory(long portfolioId, int months, int top);
```
(`MarketScope`, `RiskLevelFilter`, `AllocationBy`, `HoldingsSort` are domain enums in `domain/model/analytics/`.)

- [ ] **Step 1: Failing tests:** unknown portfolio → `NoSuchElementException`; one history fetch per distinct symbol per call (verify call count across two portfolios sharing a symbol in `overview`); `PriceRefreshService` throwing → symbol unpriced, not an exception; `AssetMetadataPort` throwing → sector null; overview ordering, pinned filter, paging/`total`, `market=BIST` and `riskLevel` → UNAVAILABLE with exact notes, mixed base currencies → aggregate nulls + note; setPinned unknown → `NoSuchElementException`.
- [ ] **Step 2–4:** Run red, implement, run green (`-Dtest=PortfolioAnalytics*Test`).
- [ ] **Step 5:** Commit: `feat(backend): add portfolio analytics use case`.

### Task 5: REST controller, DTOs and contract fixtures

**Files:**
- Create: `adapter/inbound/rest/PortfolioAnalyticsController.java` (`@RequestMapping("/api/v1/portfolios")`; endpoints: `GET /overview`, `PUT /{portfolioId}/pin`, `GET /{portfolioId}/summary`, `GET /{portfolioId}/allocation?by=HOLDING|SECTOR` (required), `GET /{portfolioId}/gains`, `GET /{portfolioId}/monthly-returns?months=1..60` (default 12), `GET /{portfolioId}/holdings/analysis?sort=WEIGHT|DAY_CHANGE|PNL` (default WEIGHT), `GET /{portfolioId}/composition-history?months=1..36&top=1..10` (defaults 6, 5))
- Create: `adapter/inbound/rest/dto/analytics/*.java` response records whose JSON field names match the OpenAPI schemas exactly
- Create: `docs/contracts/fixtures/redesign-portfolio-overview.json`, `redesign-portfolio-pin.json`, `redesign-portfolio-summary.json`, `redesign-portfolio-allocation.json`, `redesign-portfolio-gains.json`, `redesign-portfolio-monthly-returns.json`, `redesign-portfolio-holdings-analysis.json`, `redesign-portfolio-composition-history.json`
- Modify: `docs/contracts/fixtures/README.md` (one table row per fixture)
- Test: `adapter/inbound/rest/PortfolioAnalyticsControllerTest.java` (`@WebMvcTest`, `@MockitoBean PortfolioAnalyticsService`)

- [ ] **Step 1: Failing tests:** each endpoint 200 with `ContractFixtures.assertSameShape(responseBody, "<fixture>.json")` (look at `PortfolioDashboardContractTest` for usage); 404 standard error body for unknown portfolio on every `{portfolioId}` route; 400 for `by` missing/invalid, `months` 0/61, `top` 11, `limit` 0/201, `offset` −1, pin body without `pinned`; degradation case: service returns an `UNAVAILABLE` snapshot → 200 with `status: UNAVAILABLE` and null totals. Check that existing routes on `/api/v1/portfolios` (`PortfolioManagementController`, import and state controllers) still resolve — `GET /api/v1/portfolios/overview` must not collide with any existing `{portfolioId}` GET mapping.
- [ ] **Step 2:** Fixtures: write each JSON with every array non-empty and every nullable object non-null (README rule), values are hand-made test data, `currency` `"TRY"`, `asOf` an ISO instant, `notes` with one string. For `market` and `criticalRiskCount` (omitted when null), the fixture includes them with a value (`"MIXED"`, `0`) **only if** the controller test's stubbed response also produces them; otherwise leave them out — the shape test compares path sets, so fixture and stub must agree.
- [ ] **Step 3:** Run red, implement controller + DTOs, run green (`-Dtest=PortfolioAnalyticsControllerTest,PortfolioManagementControllerTest,PortfolioDashboardContractTest`).
- [ ] **Step 4:** Commit: `feat(backend): expose redesign S1 portfolio analytics endpoints`.

### Task 6: Frontend contract test against the shared fixtures

**Files:**
- Modify: `frontend/src/api/redesign/redesign.contract.test.ts` (test-only; no production frontend change)

- [ ] **Step 1:** Add one `it` per S1 fixture that loads `docs/contracts/fixtures/redesign-*.json` with the same loader `frontend/src/api/contract.test.ts` uses (`loadContractFixture`) and asserts the matching zod schema (`PortfolioOverviewSchema`, `PinStateSchema`, `PortfolioSummarySchema`, `AllocationSchema`, `GainsSchema`, `MonthlyReturnsSchema`, `HoldingsAnalysisSchema`, `CompositionHistorySchema`) parses with `.strict()` semantics if the existing contract tests use strict parsing; otherwise `safeParse(...).success === true`.
- [ ] **Step 2:** Run `npx vitest run src/api/redesign/redesign.contract.test.ts src/api/contract.test.ts`, then `npm run lint`, `npm test`, `npm run build` (each via the 120 s wrapper). A schema failure means the backend fixture is wrong: report it, do not change zod schemas.
- [ ] **Step 3:** Commit: `test(frontend): pin redesign S1 fixtures to the zod schemas`.

### Task 7: Promote S1 into the current-system spec

**Files:**
- Modify: `docs/spec/current-system/contracts.md` (add the eight endpoints with parameters, status rules and error codes)
- Modify: `docs/spec/current-system/domain-and-data.md` (portfolio analytics semantics: valuation, no-FX rule, cash not modelled, sleeve TWR formula, monthly/composition rules, realized YTD; `V13` pin column)
- Modify: `docs/spec/proposed/ui-redesign-v2.md` (§5 S1 row: "Backend implemented — see contracts.md"; leave the rest proposed)

- [ ] **Step 1:** Write the text from Domain Semantics (do not invent behavior that the code does not have — read the merged code for exact note strings).
- [ ] **Step 2:** Commit: `docs(spec): promote redesign S1 portfolio analytics to current system`.

### Task 8: Decision record

**Files:**
- Create: `docs/product/decisions/2026-10-30-redesign-s1-portfolio-analytics.md` (format of `2026-10-27-resttemplate-timeouts.md`: Recorded, Decision input = delegated to implementing agent, Scope, Decisions with why / cost if wrong / reversal)

- [ ] **Step 1:** Record every Domain Semantics choice that the spec left open: cash `null` (ledger has no cash model); no FX → foreign-currency holdings unpriced; incomplete pricing nulls totals; sleeve TWR with inflows start-of-day / outflows end-of-day (why: X-6 names external cash flows, which the ledger cannot see; start-of-day outflows divide by ~0 on liquidation); price = last daily close, not intraday quote; market filter `UNAVAILABLE` (no instrument-identity source); `riskScore`/`riskLevel` null until S2; weekly sampling for composition; `UNCLASSIFIED` sector bucket; pin as separate port/column instead of a `Portfolio` record field; aggregate nulls across base currencies.
- [ ] **Step 2:** Commit: `docs(spec): record redesign S1 analytics decisions`.

### Task 9: Verify

- [ ] Run the targeted backend selection `-Dtest=PortfolioAnalytics*Test,PortfolioPinRepositoryAdapterTest,PortfolioManagementControllerTest,PortfolioDashboardContractTest,ContractFixturesTest` and the frontend gate; record counts. Do not claim the full backend suite passed locally (120 s limit); CI is the gate.
