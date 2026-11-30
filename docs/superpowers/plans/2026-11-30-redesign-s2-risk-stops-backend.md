# UI Redesign v2 — Slice S2 Backend (Stops, Risk Alerts, Target Weights, Rebalance) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the seven S2 routes of the proposed UI redesign v2 contract. The Portföylerim risk, stop and rebalance panels and the Panel stop list already call them; today they show "Veri alınamadı". Also fill `aggregate.criticalRiskCount` in the S1 overview.

**Architecture:**
- A framework-free calculator (`PortfolioRiskCalculator`) turns an S1 `PortfolioSnapshot`, stored stop levels, stored target weights, sector info and earnings dates into result records.
- A framework-free use case (`PortfolioRiskService`, registered in `DomainConfig`) loads its inputs through ports.
- S1's private snapshot loading is extracted unchanged into a shared `PortfolioSnapshotReader`, so S1 and S2 value holdings the same way.
- Two new ports (`StopLevelPort`, `TargetWeightPort`) sit over the two tables added by migration `V14`.
- A thin controller (`PortfolioRiskController`) maps results to DTOs.

**Tech Stack:** Spring Boot 3.4.5, Java 17, JUnit 5, AssertJ, Mockito, `@WebMvcTest`, Flyway, PostgreSQL, Testcontainers; frontend Vitest + zod (test-only change).

**Spec:** `docs/spec/proposed/ui-redesign-v2.md`: §1 X-1..X-8, §3.7 (rule set, stop buckets, risk level, rebalance), §5 S2. Contract: `docs/spec/proposed/ui-redesign-v2.openapi.yaml`, tag `Risk and stops`, schemas `StopLevel`, `StopLevels`, `RiskAlerts`, `TargetWeightsWrite`, `TargetWeights` and `RebalanceSuggestions`. Wire authority for nullability: `frontend/src/api/redesign/schemas/riskAndStops.ts` and `common.ts`. Consumers: `frontend/src/components/portfolio/PortfolioPanels.tsx` (`RiskAlertsPanel`, `StopStatusPanel`, `RebalancePanel`) and `frontend/src/components/dashboard/CalendarStopsPanels.tsx`. S1 reference: `docs/superpowers/plans/2026-10-30-redesign-s1-portfolio-analytics-backend.md` and `docs/product/decisions/2026-10-30-redesign-s1-portfolio-analytics.md`. Follow S1's conventions unless this plan says otherwise.

## Global Constraints

- Branch `feat/redesign-s2-risk-stops` in worktree `C:\Users\basar\IdeaProjects\fp-s2`, based on `chore/ci-testcontainers` (PR #94), so that CI runs the Testcontainers tests. Never commit to `main`.
- All paths are under `/api/v1` and additive only. No existing path, DTO field or record component changes. The one S1 behavior change is listed in Task 4.
- Applied Flyway migrations are immutable. The new migration is `backend/src/main/resources/db/migration/V14__portfolio_stop_levels_and_target_weights.sql`.
- Domain code (`domain/**`) is framework-free, with no Spring, JPA or Jackson imports. Domain services are registered in `config/DomainConfig.java`. The controller only validates parameters, maps errors and maps DTOs.
- The app is single-user: user id `"default"`, as in `PortfolioAnalyticsService.USER_ID`.
- **Wire conventions (binding, same as S1):**
  - Every response carries `status`, `asOf` (ISO-8601 UTC instant), `currency` and `notes`.
  - Fractions are ratios at scale 6, `HALF_UP`. Money is at scale 4. Percentage points (`gapPp`) are at scale 4.
  - Missing evidence is `null` plus a note or a `skipped` entry. Never use `0` or an estimate.
- No live provider in tests. Mock `PriceRefreshService`, `AssetMetadataPort` and `MarketCalendarPort`.
- Local commands must finish within 120 s. Backend: PowerShell from `backend/`, `node ../scripts/run-with-timeout.cjs 120000 .\mvnw.cmd -q test "-Dtest=<Classes>"`, targeted only. The full suite is CI's gate. Docker Desktop is running, and `~/.docker-java.properties` already pins `api.version=1.44`, so Testcontainers tests run locally. Frontend: `node ../scripts/run-with-timeout.cjs 120000 npx vitest run <files>` from `frontend/`.
- Use Conventional Commits with scopes `db`, `backend`, `frontend`, `docs`/`spec`. Every commit ends with `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Domain Semantics (binding; decisions are recorded in `docs/product/decisions/2026-11-30-redesign-s2-risk-stops.md`)

### Stop levels

- **Storage.** There is one row per (portfolio, symbol), with nullable `stop_loss` and `take_profit`, each `> 0`, and at least one of them set. Symbols are stored trimmed and upper-cased.
- **Price.** `price` is the holding's last daily close, taken from the same series S1 uses (`ValuedHolding.series`, the newest close). It is an instrument price, so a holding whose currency differs from the portfolio base still gets a price and a distance. Stops compare instrument prices and need no FX. If the series is empty, `price` is `null`, `distance` is `null` and `status` is `NA`.
- **Signed distance** (scale 6). Positive means room left before the level:
  - `STOP_LOSS`: `d = (price − level) / price`.
  - `TAKE_PROFIT`: `d = (level − price) / price`.
- **Status buckets.** `d ≤ 0` → `BREACHED`; `d < 0.03` → `AT_RISK`; `d < 0.07` → `NEAR`; otherwise `SAFE`; no price → `NA`. The response carries `thresholds: {atRisk: 0.03, near: 0.07}`.
- **Items.** There is one `StopLevel` per stored level: a row with both levels yields two items. Every item carries `portfolioId`, `portfolioName`, `symbol`, `type`, `price`, `level`, `distance` and `status`.
- **Item order.** Sort by `distance` ascending with nulls last, then by `symbol`, then `STOP_LOSS` before `TAKE_PROFIT`.
- **Open positions only.** A row whose symbol is not an open holding (from `ledger.calculateHoldings`) is left out and adds the note `<SYMBOL>: position closed; stored levels ignored`. The row is not deleted.
- **Currency.** The response `currency` is the portfolio base currency. When a holding's currency differs from the base, add the note `<SYMBOL>: levels are in <CCY>`.
- **Status.**
  - No item → `EMPTY`.
  - Every item priced → `AVAILABLE`.
  - Some priced → `PARTIAL`.
  - None priced → `UNAVAILABLE`.
- **asOf.** `asOf` is the newest `lastObservedAt` among the series used, else `clock.instant()`.
- **PUT `/portfolios/{id}/positions/{symbol}/stop-levels`.** The body replaces both fields, and a `null` or absent field clears that level.
  - These cases return 422:
    - Both fields are null: message `at least one level is required`.
    - A value is not positive: message `levels must be positive`.
    - The symbol is not an open holding: message `no open position for <SYMBOL>`.
  - An unknown portfolio returns 404.
  - The response is one `StopLevel`, computed live: the `STOP_LOSS` item when `stopLoss` is set, otherwise the `TAKE_PROFIT` item.
- **DELETE.** Removes the row and returns 204, even when nothing was stored (idempotent). An unknown portfolio returns 404.
- **GET `/stop-levels/upcoming?pinned=true&limit=8`.**
  - `pinned` defaults to `true` and keeps pinned portfolios only.
  - `limit` must be 1..50, else 400.
  - Items come from every matching portfolio, ordered as above, then cut to `limit`. Status and notes are computed over the whole uncut set.
  - `currency` is the common base currency of the matching portfolios, or `null` with the note `portfolios use different base currencies` when they differ.
  - One series fetch per distinct symbol per request. Reuse the reader's loader.

### Risk alerts (`GET /portfolios/{id}/risk-alerts?severity=`)

The inputs are the S1 snapshot (from the reader), the stored stop levels, the sector per symbol (reader `assetInfo`, the same as S1 allocation) and the earnings dates from `MarketCalendarPort.fetchEarnings(openSymbols)`.

| Code | Severity | Condition | `symbol` | `observed` | `limit` | `action` |
|---|---|---|---|---|---|---|
| `STOP_BREACHED` | CRITICAL | stop-loss item status `BREACHED` | symbol | distance | `0` | `VIEW_STOP` |
| `STOP_AT_RISK` | WARNING | stop-loss item status `AT_RISK` | symbol | distance | `0.03` | `VIEW_STOP` |
| `HOLDING_CONCENTRATION` | WARNING | holding weight `> 0.25` | symbol | weight | `0.25` | `REVIEW` |
| `SECTOR_CONCENTRATION` | WARNING | sector weight `> 0.45` (never for `UNCLASSIFIED`) | `null` | sector weight | `0.45` | `REVIEW` |
| `DEEP_LOSS` | WARNING | `pnlPct < −0.20` | symbol | pnlPct | `-0.20` | `REVIEW` |
| `UPCOMING_EARNINGS` | INFO | earnings date in `[today, today + 7 days]` (UTC dates from `clock`) | symbol | `null` | `null` | `VIEW_CALENDAR` |

Take-profit levels never raise an alert. The spec's stop rules are about losses on long positions.

**Titles and messages** (Turkish UI copy; the frontend prints them verbatim; numbers are formatted as percents with one decimal using `.` and the `%` prefix, for example `%-21.4`):

| Code | `title` | `message` |
|---|---|---|
| `STOP_BREACHED` | `Stop seviyesi aşıldı` | `<SYMBOL> fiyatı zarar durdur seviyesinin altında.` |
| `STOP_AT_RISK` | `Stop seviyesine çok yakın` | `<SYMBOL> zarar durdur seviyesine %<d> uzaklıkta.` |
| `HOLDING_CONCENTRATION` | `Tek varlık yoğunlaşması` | `<SYMBOL> portföyün %<w> kadarını oluşturuyor (sınır %25.0).` |
| `SECTOR_CONCENTRATION` | `Sektör yoğunlaşması` | `<sector label> sektörü portföyün %<w> kadarını oluşturuyor (sınır %45.0).` |
| `DEEP_LOSS` | `Derin zarar` | `<SYMBOL> maliyetine göre %<p> zararda (sınır %-20.0).` |
| `UPCOMING_EARNINGS` | `Yaklaşan bilanço` | `<SYMBOL> <yyyy-MM-dd> tarihinde finansal sonuç açıklayacak.` |

**Skipped rules** (`skipped[]`). Missing evidence is not a pass. Each entry is `{symbol, rule, reason}`:

- `HIGH_BETA`: one entry with `symbol null` and reason `no benchmark series has an approved source (UI2-Q8)`. It is always present while open holdings exist. The beta "proxy" in `RiskMetricsCalculator` has no benchmark and must not be used.
- `LOW_CASH` and `IDLE_CASH`: one entry each, `symbol null`, reason `cash is not modelled by the ledger`. Always present while open holdings exist.
- Unpriced holding: `DEEP_LOSS` with reason `no price`. If it has a stored stop loss, also `STOP_BREACHED` with reason `no price`.
- Pricing incomplete (snapshot `value` is null): `HOLDING_CONCENTRATION` and `SECTOR_CONCENTRATION`, `symbol null`, reason `portfolio not fully priced`.
- Holding without a sector, while pricing is complete: `SECTOR_CONCENTRATION` with reason `no sector`.
- `fetchEarnings` throws: `UPCOMING_EARNINGS`, `symbol null`, reason `earnings calendar unavailable`. Unparsable event dates are ignored.

**Other rules:**

- **Order.** Severity `CRITICAL` → `WARNING` → `INFO`, then code in the table order above, then `symbol` with nulls last.
- **Filter.** `severity` filters `items` only. `counts` always counts every alert.
- **`riskScore` and `riskLevel`** are `null`, with the note `risk score awaits owner confirmation (UI2-Q6)`. UI2-Q6 is open.
- **`policyVersion`** is `"s2-default-2026-11-30"`.
- **Status.**
  - No open holdings → `EMPTY`, with no items, no skipped entries and zero counts.
  - Otherwise the snapshot status (`AVAILABLE`, `PARTIAL` or `UNAVAILABLE`), downgraded from `AVAILABLE` to `PARTIAL` when the earnings fetch failed.
  - The always-skipped `HIGH_BETA` and cash rules do **not** downgrade status. They are permanent gaps reported in `skipped`.
- **Notes.** The snapshot notes are carried over, then the UI2-Q6 note.

### Overview `criticalRiskCount` (S1 behavior change)

- `aggregate.criticalRiskCount` is the number of matching portfolios with at least one `STOP_BREACHED` condition, that is, an open holding with a stop loss whose status is `BREACHED`. It is serialized always. The `NON_NULL` annotation stays, but the value is never null.
- When any stop loss in the matching set has status `NA`, add the note `criticalRiskCount: <n> stop level(s) could not be evaluated`.
- Card `riskScore` and `riskLevel` stay `null`.
- The `riskLevel` filter still answers `UNAVAILABLE`, but its note changes from `risk levels arrive with slice S2` to `risk levels await owner confirmation of the risk score (UI2-Q6)`.
- Stop levels for all matching portfolios are loaded with one port call (`StopLevelPort.findByPortfolioIds`).

### Target weights (`GET`/`PUT /portfolios/{id}/target-weights`)

- **Storage.** One row per (portfolio, key). The key is a symbol or `CASH`, trimmed and upper-cased. `weight` is `NUMERIC(9,6)` in `[0, 1]`.
- **GET with stored rows.** `isDefault false`, targets ordered by key with `CASH` last, status `AVAILABLE`.
- **GET without stored rows.** The default policy applies, with `isDefault true`:
  - Open holdings (sorted by symbol) each get `round6(0.95 / n)`, and `CASH` gets `0.05`.
  - Add the note `default policy: equal weight with a 5% cash target`.
  - No open holdings → `targets []`, status `EMPTY`.
- **PUT.** Replaces all stored rows atomically (delete then insert in one transaction) and returns the same body as GET.
  - These cases return 422 with the message in parentheses:
    - Empty `targets` (`targets must not be empty`).
    - Blank key or key longer than 32 characters (`invalid key`).
    - Duplicate key after normalization (`duplicate key <KEY>`).
    - Weight outside `[0, 1]` (`weight out of range for <KEY>`).
    - Weights do not sum to 1 within 0.0001 (`weights must sum to 1`).
  - Keys that are not held are allowed.
  - An unknown portfolio returns 404.
- **currency.** The portfolio base currency. **asOf** is `clock.instant()`.

### Rebalance suggestions (`GET /portfolios/{id}/rebalance-suggestions?thresholdPp=5`)

- `thresholdPp` defaults to 5. It must satisfy `0 < thresholdPp ≤ 100`, else 400.
- The targets are the stored rows, or the default policy when none are stored.
- **Cash has no model.** The `CASH` key is reported with `target` = the cash target and `current`, `gapPp`, `direction` and `notionalToClose` all `null`. Non-cash targets are renormalized over the invested part: `t' = t / S`, where `S` is the sum of the non-cash targets (all `t'` are 0 when `S = 0`). Add the note `cash is not modelled by the ledger; holding gaps are measured within the invested part`.
- The keys are the union of the non-cash target keys and the open-holding symbols, plus `CASH` when a cash target exists.
- For each non-cash key, `current = value_i / snapshot.value` (0 for a target key not held). This is only defined when `snapshot.value` is non-null.
  - `gapPp = (t' − current) × 100`.
  - `direction`: when `|gapPp| > thresholdPp`, it is `INCREASE` for a positive gap and `REDUCE` for a negative one; otherwise `NONE`.
  - `notionalToClose = (t' − current) × snapshot.value` (money, signed, positive means increase). It is set only for `INCREASE` and `REDUCE`, and is `null` for `NONE`.
  - When `snapshot.value` is null, `current`, `gapPp`, `direction` and `notionalToClose` are `null` for every key. `target` is still `t'`.
- **Order.** `|gapPp|` descending with nulls last, then key, with `CASH` always last.
- **Status.**
  - No open holdings and no stored targets → `EMPTY`.
  - Open holdings → the snapshot status.
  - Stored targets but no open holdings → `AVAILABLE`. Every current is 0, every gap equals the target, and `notionalToClose` is `null` because the value is 0. Add the note `nothing is held`.
- `currency` is the base currency. `asOf` is the snapshot `asOf`.
- No quantity is computed and no order is created (X-8). The existing `POST /portfolio/rebalance-check` is untouched.

## File Structure

All Java paths are under `backend/src/main/java/com/ozkaslibasar/financeproject/`. Tests mirror them under `backend/src/test/java/...`.

| File | Responsibility |
|---|---|
| `db/migration/V14__portfolio_stop_levels_and_target_weights.sql` | two tables |
| `domain/port/outbound/StopLevelPort.java`, `TargetWeightPort.java` | persistence ports |
| `adapter/outbound/persistence/StopLevelRepositoryAdapter.java`, `TargetWeightRepositoryAdapter.java` | `JdbcTemplate` adapters (mirror `PortfolioPinRepositoryAdapter`) |
| `domain/service/PortfolioSnapshotReader.java` | snapshot, series loader and asset info, extracted from `PortfolioAnalyticsService` |
| `domain/model/risk/*.java` | `StoredStopLevel`, `StopLevelType`, `StopStatus`, `StopLevelItem`, `StopLevelsResult`, `RiskAlert`, `RiskAlertsResult`, `SkippedRule`, `TargetWeight`, `TargetWeightsResult`, `RebalanceItem`, `RebalanceResult`, `PortfolioRuleViolationException` |
| `domain/service/PortfolioRiskCalculator.java` | pure rules (no ports) |
| `domain/service/PortfolioRiskService.java` | use case |
| `adapter/inbound/rest/PortfolioRiskController.java` and `adapter/inbound/rest/dto/risk/*.java` | HTTP and DTOs |
| `adapter/inbound/rest/GlobalExceptionHandler.java` | `PortfolioRuleViolationException` → 422 |
| `docs/contracts/fixtures/redesign-*.json` | one fixture per S2 response |

---

### Task 1: Persistence (migration, ports, adapters)

**Files:** the migration, both ports, both adapters, `StopLevelRepositoryAdapterTest`, `TargetWeightRepositoryAdapterTest`. Also modify `backend/src/test/java/.../integration/CoreSystemIntegrationTest.java`.

**Migration:**

```sql
CREATE TABLE portfolio_stop_levels (
    portfolio_id BIGINT NOT NULL,
    symbol VARCHAR(32) NOT NULL,
    stop_loss NUMERIC(19,6),
    take_profit NUMERIC(19,6),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_portfolio_stop_levels PRIMARY KEY (portfolio_id, symbol),
    CONSTRAINT fk_portfolio_stop_levels_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolios(id) ON DELETE CASCADE,
    CONSTRAINT ck_portfolio_stop_levels_positive CHECK ((stop_loss IS NULL OR stop_loss > 0) AND (take_profit IS NULL OR take_profit > 0)),
    CONSTRAINT ck_portfolio_stop_levels_any CHECK (stop_loss IS NOT NULL OR take_profit IS NOT NULL)
);

CREATE TABLE portfolio_target_weights (
    portfolio_id BIGINT NOT NULL,
    target_key VARCHAR(32) NOT NULL,
    weight NUMERIC(9,6) NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_portfolio_target_weights PRIMARY KEY (portfolio_id, target_key),
    CONSTRAINT fk_portfolio_target_weights_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolios(id) ON DELETE CASCADE,
    CONSTRAINT ck_portfolio_target_weights_range CHECK (weight >= 0 AND weight <= 1)
);
```

**Interfaces produced** (records in `domain/model/risk`):

```java
public record StoredStopLevel(long portfolioId, String symbol, BigDecimal stopLoss, BigDecimal takeProfit) {}
public record TargetWeight(String key, BigDecimal weight) {}

public interface StopLevelPort {
    List<StoredStopLevel> findByPortfolioId(long portfolioId);
    List<StoredStopLevel> findByPortfolioIds(Collection<Long> portfolioIds); // empty input -> empty list, no query
    void upsert(StoredStopLevel level);           // insert or replace both columns, updated_at = now
    void delete(long portfolioId, String symbol); // no-op when absent
}

public interface TargetWeightPort {
    List<TargetWeight> findByPortfolioId(long portfolioId); // ordered by key
    void replace(long portfolioId, List<TargetWeight> targets); // delete + insert, one transaction
}
```

- [ ] **Step 1:** Write the adapter tests first. Mirror `PortfolioPinRepositoryAdapterTest`: Testcontainers, `disabledWithoutDocker = true`, the same base setup.
  - Stop levels: upsert then read; upsert again replaces both columns, and a null clears that column; delete is idempotent; `findByPortfolioIds` with two portfolios and with an empty set; the DB rejects `stop_loss = 0`.
  - Target weights: `replace` twice keeps only the second set; ordered by key; rows cascade-delete when the portfolio is deleted.
- [ ] **Step 2:** Update `CoreSystemIntegrationTest.flywayCreatesTheCompletePersistenceSchema`: expect version `"14"` and the two new tables in the table list.
- [ ] **Step 3:** Run red, implement, run green: `-Dtest=StopLevelRepositoryAdapterTest,TargetWeightRepositoryAdapterTest,CoreSystemIntegrationTest`. Confirm in the Surefire XML that `skipped="0"`.
- [ ] **Step 4:** Commit: `feat(db): add stop level and target weight tables and ports`.

### Task 2: Extract `PortfolioSnapshotReader` (pure refactor)

**Files:** create `domain/service/PortfolioSnapshotReader.java`. Modify `PortfolioAnalyticsService.java` and `config/DomainConfig.java`, plus the S1 service tests if they construct the service.

- [ ] **Step 1:** Move `SeriesLoader`, `snapshotOf(...)`, `assetInfo(...)` and the history-range helpers that the snapshot needs into a framework-free `PortfolioSnapshotReader`. It is built from `PortfolioTransactionPort`, `AssetMetadataPort`, `PriceRefreshService`, `PortfolioLedgerService` and `PortfolioAnalyticsCalculator`.
  - Public API: `Loader newLoader()` (a per-request cache of one fetch per symbol); `PortfolioSnapshot snapshot(Portfolio, Loader, Instant now)`; `PortfolioSnapshot snapshot(Portfolio, List<PortfolioTransaction>, Loader, Instant)`; `Map<String, AssetInfo> assetInfo(PortfolioSnapshot)`.
  - `PortfolioAnalyticsService` delegates to it. Its behavior must not change.
- [ ] **Step 2:** Run every S1 test green with no assertion edits: `-Dtest=PortfolioAnalytics*Test`. Changing constructor arguments in test setup is fine.
- [ ] **Step 3:** Commit: `refactor(backend): extract portfolio snapshot reader`.

### Task 3: Risk calculator (pure)

**Files:** the `domain/model/risk/*` records and enums, `domain/service/PortfolioRiskCalculator.java` and `PortfolioRiskCalculatorTest.java`.

The calculator methods take plain inputs (snapshot, stored levels, portfolio id and name, `Map<String, AssetInfo>`, `List<EarningsEvent>` or a failure flag, targets, a threshold, `LocalDate today`, `Instant now`) and return the results. It has no ports and no clock.

- [ ] **Step 1: Write failing tests** with hand-computed expectations for every rule in Domain Semantics:
  - **Stop distances and buckets:** a stop loss below price is `SAFE`, `NEAR` at 5 %, `AT_RISK` at 2 %, and `BREACHED` exactly at the level and below it; a take profit reached is `BREACHED`; the take-profit sign is inverted; no series gives `NA` with null distance.
  - **Stop items:** two items from one row; order (distance, nulls last, symbol, type); closed-position note; foreign-currency note; status EMPTY, AVAILABLE, PARTIAL and UNAVAILABLE.
  - **Every alert code** fires at just over the limit and does not fire at exactly the limit, except the `d ≤ 0` breach.
  - **Alert text:** exact title and message strings; observed, limit and action.
  - **Sector:** `UNCLASSIFIED` never fires.
  - **Skipped entries:** every case, with exact reasons.
  - **Alert list:** severity filter versus counts; ordering; status rules, including the earnings-failure downgrade; the EMPTY shape.
  - **Default targets:** for 3 holdings, `0.316667` each plus `0.05`; for 0 holdings, an empty list.
  - **Target validation:** each of the five 422 messages; sum tolerance 0.0001 passes and 0.00011 fails.
  - **Rebalance:** renormalization, gaps and directions at the threshold boundary, signed notional, the `CASH` row with nulls, a target key that is not held, a holding without a target (target 0 → REDUCE), incomplete pricing nulling the gap fields, the stored-targets-but-nothing-held case, and order.
- [ ] **Step 2:** Run red (`-Dtest=PortfolioRiskCalculatorTest`), implement, run green.
- [ ] **Step 3:** Commit: `feat(backend): add portfolio risk, stop and rebalance rules`.

### Task 4: Use case and overview change

**Files:** `domain/service/PortfolioRiskService.java` and `PortfolioRiskServiceTest.java`, `config/DomainConfig.java`. Modify `PortfolioAnalyticsService.java` and its overview test.

```java
public StopLevelsResult stopLevels(long portfolioId);
public StopLevelItem putStopLevel(long portfolioId, String symbol, BigDecimal stopLoss, BigDecimal takeProfit);
public void deleteStopLevel(long portfolioId, String symbol);
public StopLevelsResult upcomingStopLevels(boolean pinnedOnly, int limit);
public RiskAlertsResult riskAlerts(long portfolioId, AlertSeverity severityOrNull);
public TargetWeightsResult targetWeights(long portfolioId);
public TargetWeightsResult putTargetWeights(long portfolioId, List<TargetWeight> targets);
public RebalanceResult rebalance(long portfolioId, BigDecimal thresholdPp);
```

- [ ] **Step 1: Write failing tests:**
  - An unknown portfolio throws `NoSuchElementException` on every method.
  - `putStopLevel` validation throws `PortfolioRuleViolationException` with the exact message. The symbol is normalized before both the open-position check and storage.
  - A `MarketCalendarPort` exception becomes the skipped entry and the PARTIAL downgrade.
  - `PriceRefreshService` throwing makes the symbol unpriced.
  - `upcoming`: one fetch per symbol across portfolios, the pinned filter, the limit cut after ordering, status over the uncut set, `limit` 0 or 51 → `IllegalArgumentException`.
  - `rebalance` with `thresholdPp` 0 or 101 → `IllegalArgumentException`.
  - Overview: `criticalRiskCount`, the NA note and the new `riskLevel` note text. Update the S1 test that asserted the old note.
- [ ] **Step 2:** Run red, implement, run green: `-Dtest=PortfolioRisk*Test,PortfolioAnalytics*Test`.
- [ ] **Step 3:** Commit: `feat(backend): add portfolio risk use case and critical risk count`.

### Task 5: REST controller, DTOs and contract fixtures

**Files:** `adapter/inbound/rest/PortfolioRiskController.java`, `adapter/inbound/rest/dto/risk/*.java`, `GlobalExceptionHandler.java` (`PortfolioRuleViolationException` → 422 with the standard error body), `PortfolioRiskControllerTest.java`, and these fixtures: `docs/contracts/fixtures/redesign-stop-levels.json`, `redesign-stop-level.json`, `redesign-risk-alerts.json`, `redesign-target-weights.json`, `redesign-rebalance-suggestions.json`. Also update `redesign-portfolio-overview.json` (or whatever the S1 overview fixture is named) to include `criticalRiskCount`.

- [ ] **Step 1: Write failing tests.**
  - Each route returns 200 and the body matches its fixture via `ContractFixtures.assertSameShape(...)`; see `PortfolioAnalyticsControllerTest`.
  - 404 with the standard error body for an unknown portfolio on every `{portfolioId}` route.
  - 422 for each rule violation (stop PUT and target PUT).
  - 400 for an invalid `severity`, `limit` 0 or 51, `thresholdPp` 0, and a malformed body.
  - DELETE returns 204.
  - Routes must not collide with the S1 `/portfolios/{portfolioId}/...` mappings or `PortfolioManagementController`. Include one test that `GET /api/v1/stop-levels/upcoming` resolves.
- [ ] **Step 2: Fixtures.** Follow the README rule: every array is non-empty and every nullable object is non-null. Use hand-made values, `currency "TRY"` and an ISO `asOf`. Fixture and controller stub must produce the same field set. The S2 fields that are omitted when null: `StopLevel.portfolioName` and `type` are always present, and `RiskAlert.action` is always present.
- [ ] **Step 3:** Run green: `-Dtest=PortfolioRiskControllerTest,PortfolioAnalyticsControllerTest,PortfolioDashboardContractTest`.
- [ ] **Step 4:** Commit: `feat(backend): expose redesign S2 risk, stop and rebalance endpoints`.

### Task 6: Frontend contract test against the shared fixtures

**Files:** `frontend/src/api/redesign/redesign.contract.test.ts`.

- [ ] **Step 1:** Add one `it` per new fixture, using the same loader and parse style as the S1 cases in that file. Map `StopLevelsSchema`, `StopLevelSchema`, `RiskAlertsSchema`, `TargetWeightsSchema` and `RebalanceSuggestionsSchema`, and re-check the overview fixture.
- [ ] **Step 2:** Run `npx vitest run src/api/redesign/redesign.contract.test.ts src/api/contract.test.ts`, then `npm run lint`, `npm test` and `npm run build`, each through the 120 s wrapper. If a schema fails, the backend fixture or DTO is wrong: report it and do not change the zod schemas.
- [ ] **Step 3:** Commit: `test(frontend): pin redesign S2 fixtures to the zod schemas`.

### Task 7: Promote S2 into the current-system spec

**Files:** `docs/spec/current-system/contracts.md` (the seven routes, status codes, notes and the overview change), `docs/spec/current-system/domain-and-data.md` (V14 tables, rule set, stop buckets, rebalance math), and `docs/spec/proposed/ui-redesign-v2.md` §5 S2 row, marked "Implemented (2026-11-30; riskScore, beta and cash rules stay unavailable)".

- [ ] **Step 1:** Write from the merged code. Copy note strings exactly, and do not describe behavior the code does not have.
- [ ] **Step 2:** Commit: `docs(spec): promote redesign S2 risk and stops to current system`.
