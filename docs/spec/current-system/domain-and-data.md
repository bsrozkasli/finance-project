# Current-System Domain and Data Contract

**Status:** Verified brownfield baseline

**Last verified:** 2026-10-01

This document owns domain invariants, financial-calculation boundaries,
persistence semantics, and relational data ownership.

## Domain Boundary

Domain models and services are pure Java. Constructors/record compact
constructors enforce invariants before adapters persist or expose an object.
Infrastructure is accessed through outbound ports; controllers do not replace
ports with in-memory state.

## Core Invariants

### Assets

- `Asset.symbol` is required, non-blank, trimmed, and normalized to uppercase.
- `name`, `type`, and `metadataStatus` are required.
- `providerSymbol` defaults to the canonical symbol and is normalized.
- Metadata state is explicit: `VERIFIED`, `PARTIAL`, or `UNAVAILABLE` according
  to provider/mapping evidence. Missing evidence is not fabricated.
- The internal instrument-eligibility domain rule returns current provider
  observations with their source and retrieval time for research, but a
  `CURRENT_OBSERVATION` never proves point-in-time stock/ETF eligibility.
  Only a point-in-time master classification can pass that gate; no master
  adapter or public eligibility consumer is wired yet.
- The internal `ResearchEvidenceService` records immutable evidence revisions
  from caller-supplied fields, bound to the `InstrumentIdentity` they were
  captured for, and retains them append-only through `ResearchEvidencePort`
  (V9). A field has a raw value or a typed missing reason, never both, plus
  source, retrieval time and freshness; present values also require
  observation time, which cannot follow retrieval. A field name may repeat for
  different periods or sources. Revisions receive a new UUID and retain the
  previous ID; only the latest revision of a symbol can be revised. No
  provider fetch, public endpoint, quality grade, or external-use permission
  is attached to this research model.
- `EvidencePolicies` defines the two approved Evidence Strength policies as
  versioned immutable data: `stock-v1` (six mandatory fields, sixteen weighted
  optional fields summing to 100) and `etf-v1` Option A (mandatory
  `price.close`, six weighted fund and price fields summing to 100), approved
  2026-10-26 for personal use. Freshness windows are 5 or 400 days per field.
  They do not cover instruments other than STOCK/ETF, OQ-4 labels, PEG or
  Portfolio Fit, the seven section statuses, or external use. No code yet
  produces snapshots with these field names, so nothing consumes the policies
  outside tests, and ETF fund fields have no data source (an ETF reads at most
  Low today).

### Price history

- Symbol, OHLCV values, and timestamp are required.
- High must be greater than or equal to low.
- Open, high, low, close, and volume cannot be negative.
- The relational uniqueness boundary is `(asset_id, price_timestamp)` in
  `price_history`.
- Provider rows whose symbol does not match the requested symbol are rejected
  before persistence.

### Portfolio transactions and holdings

- A transaction requires a portfolio and action. Missing values default to
  `assetType=OTHER`, `currency=USD`, `fee=0`, `fxRateToBase=1`,
  `tradeDate=today`, `source=MANUAL`, and `userId=default`. Quantity and price
  default to zero only for actions that do not require them; required null values
  are rejected before a default can apply.
- Currency is trimmed, uppercased, and checked only for a three-character length;
  the current model does not validate membership in the ISO 4217 code set.
- Fee must be non-negative and the FX rate must be positive after defaults apply.
- BUY, SELL, and MANUAL_VALUATION require positive quantity. BUY, SELL, and
  MANUAL_VALUATION require a non-negative price.
- Symbol is required for BUY, SELL, DIVIDEND, and MANUAL_VALUATION.
- BUY increases quantity and base-currency cost basis including fees.
- SELL cannot exceed the current holding. It removes average cost, subtracts
  fees from proceeds, and records realized PnL.
- A fully sold holding is removed from the derived positive-holdings view and
  its cost basis becomes zero; historical transactions remain the ledger.
- DIVIDEND and FEE actions affect realized PnL without fabricating a holding.
  A FEE without a symbol (allowed, since FEE does not require one) reaches no
  position and therefore no realized PnL; portfolio-level cash is not modelled.
- A MANUAL transaction gets an `origin_locator` of `manual:<UUID>` once, at
  creation; persistence never rewrites it (`updatable=false`). V8 gives existing
  manual rows `manual:legacy:<row-id>`, which names only their known persisted
  origin. A database check requires a `manual:` locator for MANUAL rows, and
  `(source, origin_locator)` is unique. Every CSV event created by the CSV import
  (V12) carries a `csv:<sha256 hex>` locator, with `#<n>` appended for the n-th
  identical row of a file (n >= 2); the hash covers the portfolio id, the user id and the nine economic columns
  (R-10), so it is independent of row order and of the notes but differs per
  portfolio. A `source=CSV` event posted through
  the manual transaction route has no import lineage and may still have a `NULL`
  locator.
- A ledger event is never physically deleted. `DELETE .../transactions/{id}` sets
  the nullable `voided_at` once; the row, its id and its `(source, origin_locator)`
  stay (the locator remains reserved). `findByPortfolioIdAndUserId`,
  `findByIdAndPortfolioIdAndUserId`, holdings and `PortfolioStateService.stateAt`
  see only events with `voided_at IS NULL`; `findByIdsIncludingVoided` returns
  events active or voided for replaying stored states. `voidedAt` is not exposed
  in route responses and is not part of the state version.
  `PortfolioLedgerService.voidTransaction` (R-17) runs under the same
  `PortfolioLedgerLockPort.withPortfolioLock` as additions: it reads the active
  events, replays the remaining ones (without the target), and throws
  `LedgerInconsistencyException` (route `409`) when that replay is invalid, changing
  nothing; an id that is not active throws `NoSuchElementException` (route `404`).
  Otherwise the same-transaction work (the linked journal delete) runs and then the
  event is voided, in one transaction. The lock transaction is pinned to
  `READ COMMITTED` (R-18) because a waiter must see the committed insert or void it
  waited for; do not change that isolation level.
  `PortfolioPositionController.addPosition` is `@Transactional`, so its ledger
  addition joins that outer transaction and the template's `READ COMMITTED` setting
  is not applied there; PostgreSQL's default is also `READ COMMITTED` and the
  application does not change it, so the lock stays correct, but a change of the
  default would need that path revisited (R-18 addendum).
- The internal `PortfolioStateService` derives a `PortfolioState` from accepted
  ledger events (each has an id and belongs to the requested portfolio and
  user) traded on or before an as-of date. It lists every traded symbol,
  including positions closed back to zero (`CLOSED`, never valued), with
  quantity, cost basis and realized PnL, plus the source event ids, the
  portfolio base currency, an `exposureStatus` and the `valuationInputs` used.
  Exposures (decision D-2) use only retained prices: the latest stored close on
  or before the as-of date, with the stored `Asset.currency` as price currency;
  nothing is fetched from providers. An open position is valued only when the
  price, position and base currencies are equal (no FX conversion). Currencies
  are compared exactly (R-15): the price currency is only trimmed, never
  case-folded, so a provider's `GBp` or `ZAc` (pence, cents) or a lower-case code
  is a `CURRENCY_MISMATCH` against `GBP`, `ZAR` or `USD`, and the stored valuation
  input keeps the provider's exact case. State responses write decimals without
  trailing zeros or exponent notation, so create and replay bodies match. Its status,
  checked in this order, is `CURRENCY_UNKNOWN` (no asset or blank currency),
  `CURRENCY_MISMATCH`, `NO_PRICE`, `STALE_PRICE` (close older than 7 calendar
  days; exactly 7 is current) or `PRICED`. Market value is quantity x close for
  `PRICED` and `STALE_PRICE` only. Weights exist only when every open position
  is `PRICED` (`COMPLETE`): market value over the total, and per
  `PortfolioAssetType` sums, divided at 10 decimals `HALF_UP`. Any other open
  status (or a zero total) gives `PARTIAL` with every weight null and an empty
  `assetTypeWeights`; no open positions gives `EMPTY`. The version is
  `pstate-v2:` and a SHA-256 over the portfolio, user, as-of date, base
  currency, each event's economic and lineage fields in id order and, per
  position in symbol order, its valuation status, close, price date and price
  currency (numbers without trailing zeros); notes, timestamps and `voidedAt`
  are excluded. `project` with explicit `ValuationInput`s and a base currency
  reproduces a state without reading prices; the price-port path builds those
  inputs and delegates to it. `stateAt` reads the base currency through
  `PortfolioPort`. Because transactions are voided and never deleted, and
  `findByIdsIncludingVoided` returns voided events, a version stays
  reproducible from its stored event ids and valuation inputs after a later void.
- CSV imports are staged in two tables (V12) behind `PortfolioCsvImportPort`:
  `portfolio_csv_imports` (portfolio, user, file SHA-256, status `STAGED` or
  `ACCEPTED`, created and accepted times; cascade with the portfolio) and
  `portfolio_csv_import_rows` (batch, row number, raw line, nullable locator, status
  `VALID`, `INVALID`, `DUPLICATE`, `ACCEPTED` or `REJECTED`, message, the parsed
  values as columns, nullable accepted transaction id; unique `(batch_id,
  row_number)`). Staging marks a row `DUPLICATE` when
  `PortfolioTransactionPort.existsBySourceAndOriginLocator` finds its locator in the
  ledger, voided events included. Acceptance runs `PortfolioCsvImportService.accept`
  without an outer transaction: the `VALID` rows, in trade-date then row-number
  order, are accepted in chunks of 200 (R-21, `ACCEPT_CHUNK_SIZE`). A chunk runs
  `PortfolioLedgerService.inLedgerChunk` under the portfolio lock: the active ledger is
  read once, each row is validated by `LedgerChunk.add` against running positions
  (the same `applyTransaction` rules as `addTransaction`), and the chunk's ledger
  inserts and row outcomes commit together; a chunk that fails rolls back whole and
  its rows stay `VALID`. Positions are independent per symbol, so the view keeps each
  symbol's events in replay order. A row dated on or after its symbol's latest event is
  applied to the running position; a back-dated row (R-24) replays all of its own symbol's events (not only the later ones) with the new row in its place, with the same `applyTransaction` rules, and the replayed position replaces the running one (no second full re-seed). A randomized
  differential test (`PortfolioLedgerChunkDifferentialTest`, fixed seed, 300 sequences
  of BUY/SELL/DIVIDEND/FEE/CASH_DEPOSIT incl. symbol-less events, several asset types and currencies, back-dated, same-date and oversell attempts, split across several chunks) checks the
  accept/reject decisions and final quantity, cost basis and realized PnL equal
  sequential `addTransaction`. Rows whose locator already exists are settled after the
  chunk commits. Measurements (single source for these figures; real PostgreSQL, developer machine, 5,000 valid rows alternating BUY/SELL over 50 symbols, `PortfolioCsvImportPerformanceTest`): appended rows accepted in 191 s with the original per-row replay and in 23.5 s chunked on an idle machine; a later run on a loaded machine gave 31.2 s and the range seen was 23.5-40 s, so the 30 s target is met only on an idle machine and is not guaranteed under load. A back-dated historical file into a portfolio holding 50 newer events accepted in 46.8 s with the first chunked version (full replay twice per row) and 27.2 s with the per-symbol replay (target 60 s). Staging took 16-23 s. A single-symbol 5,000-row back-dated file (alternating BUY/SELL over one symbol, into a portfolio holding one newer event for it; opt-in case `stagesAndAcceptsAFullFileOfBackDatedRowsForOneSymbol`, developer machine, 2026-10-26, one run) staged in 23.6 s and accepted in 46.0 s (target 60 s), against 27.2 s for the 50-symbol case, because it replays that one symbol's whole event list per row (R-32). The whole test class took 107 s including context start, so it is close to the 120 s Surefire fork limit; the opt-in workflow runs it in its own invocation. The backup/restore exercise takes about 50-55 s on an idle machine and up to about 85 s on a loaded one (see `operations.md`). Opt-in commands (R-25, R-30), from `backend\` in PowerShell: `.\mvnw.cmd "-Dtest=PortfolioCsvImportPerformanceTest" "-Dcsv.perf=true" test` and `.\mvnw.cmd "-Dtest=PortfolioBackupRestoreTest" "-Dbackup.restore=true" test`. The pom hard-codes `forkedProcessTimeoutInSeconds=120`, so an opt-in run longer than that reports BUILD FAILURE after the tests passed; the verdict comes from the surefire reports (`backend/target/surefire-reports`), not the Maven exit code. The 5,000-row cases run in the background for that reason. A 300-row back-dated case with a 60 s bound runs by default. Every ledger
  addition (manual and CSV) runs its read, validation and save inside
  `PortfolioLedgerLockPort.withPortfolioLock` (R-13): one transaction that first
  locks the portfolio row (`SELECT ... FOR UPDATE`), so additions to one portfolio
  are serialized, and so are voids (below), so concurrent additions and voids cannot
  jointly oversell or leave an unreplayable ledger. Under that lock a CSV event whose
  locator already exists throws `DuplicateOriginLocatorException`. A ledger
  `IllegalArgumentException` marks the row `REJECTED`. When the locator already
  exists, the service looks up the active event: if there is one in this portfolio
  and no other row has recorded it, the row is recorded `ACCEPTED` with that event's
  id (this repairs an interrupted accept and a concurrent accept of the same batch;
  `portfolio_csv_import_rows.transaction_id` is unique, so a claim is exclusive);
  if another row owns it, or only a voided event exists, the row is `DUPLICATE`. A
  row outcome is written only while the row is still `VALID`, and a refused write is
  re-read rather than assumed. Accepting an `ACCEPTED` batch returns it unchanged,
  and an interrupted acceptance leaves a `STAGED` batch that resumes. `INVALID`
  rows never reach the ledger.
- Portfolio States are persisted append-only through `PortfolioStatePort`
  (V11): `portfolio_states` (version, portfolio, user, as-of date, base
  currency, exposure status, created time; unique `(portfolio_id, version)`,
  cascade with the portfolio), `portfolio_state_events` (state id, transaction
  id; no foreign key to transactions so voided events stay referenced) and
  `portfolio_state_valuations` (symbol, nullable close, price date and price
  currency). `saveIfAbsent` inserts with `ON CONFLICT DO NOTHING` and returns the
  stored row and whether it was created; nothing is updated or deleted.
  `PortfolioStateService.create` derives a state with `stateAt` and stores it;
  `replay` loads the stored row, reads its events with `findByIdsIncludingVoided`,
  re-projects with the stored inputs and base currency, and compares the
  replayed version string with the stored one (never record equality, because a
  database round-trip changes numeric scale). A missing event or a different
  version throws `PortfolioStateMismatchException` (`409`).
- Journal records may link to a portfolio/transaction, but journal decision
  history is not implicitly deleted when a position is sold.

### Portfolio analytics (redesign S1, 2026-10-30)

`PortfolioAnalyticsService` loads inputs through ports; `PortfolioAnalyticsCalculator`
(which constructs `PortfolioReturnSeries`) holds the pure math. The service,
calculator and ledger are registered in `DomainConfig`. Wire shapes are in
`contracts.md`; the choices the requirements left open are in
`docs/product/decisions/2026-10-30-redesign-s1-portfolio-analytics.md`.

- **Prices.** For each symbol the service reads daily closes through
  `PriceRefreshService.getFreshHistory(symbol, "1d", range)`, one fetch per symbol
  and range per request. The analytics use the last stored row per calendar day from
  `price_history`. That table has no interval column, so a stored intraday bar, or the
  provider's in-session current-day bar, can act as that day's close (known gap,
  see the decision record). `price` is the last such close, `previousClose` the one
  before it, `priceDate` its date. A thrown exception is an empty series.
  `PriceRefreshService` remembers the last refresh attempt per symbol, interval and
  range for 10 minutes (success, failure or empty answer), so repeated panel requests
  inside that window read stored rows without calling the provider. Snapshot endpoints
  use `3mo`; history endpoints use the smallest of `3mo`, `6mo`, `1y`, `2y`, `5y`
  covering `months + 1` months (capped at `5y`). Asset metadata is looked up once per
  distinct symbol per request.
- **Stale prices.** A priced holding whose `priceDate` is more than 5 calendar days
  before the request date (UTC) adds the note `<SYMBOL>: last close <yyyy-MM-dd>`;
  status and totals are unchanged.
- **No FX.** A holding is priced only when its series is non-empty and its ledger
  currency equals the portfolio `baseCurrency` (case-insensitive). The price history
  carries no currency, so the ledger currency of the holding (for history
  endpoints, of the symbol's first BUY/SELL/DIVIDEND transaction) is compared.
  Otherwise the holding is unpriced and a note says why.
- **Cash is not modelled.** The ledger has no cash balance, so `cash` and
  `cashWeight` are always `null` and no `CASH` slice exists.
- **Totals.** `value`, `dayChange`, `dayChangePct`, `unrealizedPnl` and
  `unrealizedPnlPct` are `null` unless every open holding is priced; `dayChange` is
  also `null` when any holding lacks a previous close (note
  `dayChange unavailable: <SYMBOL> has no previous close`, first symbol
  alphabetically). Row values are rounded to
  4 decimals first and totals are sums of the rounded rows, so rows reconcile with
  the total.
- **Figures.** `value = quantity x price`; `dayChange = sum(quantity x (price -
  previousClose))`; `dayChangePct = dayChange / (value - dayChange)`;
  `pnl = value - costBasis` and `pnlPct = pnl / costBasis` (`null` when the base is 0);
  `unrealizedPnlPct = unrealizedPnl / sum(costBasis)`; `weight = value / total`.
- **Realized P&L YTD.** All-time `realizedPnl` of the ledger positions (average-cost
  rule, active transactions only) minus the same figure over transactions with
  `tradeDate` before 1 January of the current UTC year.
- **Window returns.** `return1D/1W/1M = price / reference - 1` with reference
  `previousClose`, the floor close on or before `priceDate - 7 days`, or on or before
  `priceDate - 1 month`; `null` without a reference.
- **weightDelta1M** (percentage points) = `(weight now - weight one month ago) x 100`.
  The earlier weight uses the holdings the ledger had on `priceDate - 1 month` valued
  at floor closes. It is `null` when the total is unavailable now, when any holding
  at that date has no usable price or is in another currency (note
  `weightDelta1M unavailable: <SYMBOL> not priced one month ago`), or when nothing was
  held then (or the total then is not positive; note
  `weightDelta1M unavailable: nothing held on <yyyy-MM-dd>`). A symbol not held then has weight 0.
- **Daily valuation series.** Dates are the union of close dates of every symbol ever
  bought, up to the last of them, plus all trade dates. `V(d) = sum(held quantity(d) x
  floor close(d))` with carry-forward; held quantity comes from
  `calculateHoldingsByDate`. `V(d)` is `null` when any held symbol is unpriced.
  The "last available close date" is the newest close among symbols the portfolio
  ever bought.
- **Sleeve time-weighted return.** Per day, in base currency (`fxRateToBase`):
  inflows `I = sum BUY (quantity x price + fee) + sum FEE fee`; outflows
  `O = sum SELL (quantity x price - fee) + sum DIVIDEND price`. Inflows are applied at
  the start of the day, outflows at the end:
  `r = (V(d) + O - V(d-1) - I) / (V(d-1) + I)`, with `V(d-1) = 0` before the first
  holding. `r` is `null` when `V(d)` or `V(d-1)` is `null` or the denominator is not
  positive. Outflows are not applied at the start because a full liquidation would
  divide by about zero. `TRANSFER_IN`, `TRANSFER_OUT` and `MANUAL_VALUATION` carry no
  flow. A day with no holdings before or after (for example a dividend after a full
  liquidation) is skipped.
- **Monthly returns.** The window is the `months` calendar months ending with the
  month of the last available close (the current month is partial). A month's return
  is the product of `(1 + r)` over its days minus 1, rounded to 6 decimals; it is
  `null` when any daily `r` in it is `null` or nothing was held. `positiveMonths`
  counts non-null values above 0; `best` and `worst` are the maximum and minimum
  non-null months. With no close at all the window anchors on the request month and
  every month is `null`.
- **Composition history.** Sample dates are the last available close date of each ISO
  week within `months` months before the last close. The `top` currently held symbols
  by latest value (descending, ties by symbol) get their own series; every other
  symbol held at any sample date is summed into `OTHERS` (emitted only when such
  symbols exist; the sum is unrounded and rounded once). Per date: not held `0`;
  held and priced `quantity x floor close`; held and unpriced `null`; `OTHERS` is
  `null` when any member is `null`.
- **Sector and name** come from `AssetMetadataPort.fetchMetadata`; a thrown exception
  or empty result leaves them `null`, and the holding falls in the `UNCLASSIFIED`
  bucket.
- **Pin state** lives behind `PortfolioPinPort` (adapter `PortfolioPinRepositoryAdapter`)
  and the `portfolios.pinned` column (`V13`); the `Portfolio` record and the existing
  portfolio endpoints are unchanged. Setting the state is idempotent and answers
  not-found for a portfolio that is not the default user's.

### Journal and watchlists

- Journal trades persist through `JournalTradePort`; controllers do not keep
  authoritative journal state in memory.
- A journal trade's `purchasePrice` is historical transaction evidence. An
  unavailable current market price remains `null`; the domain never substitutes
  purchase price for `currentPrice`, `marketValue`, `pnl`, or `returnPct`.
- Open trades may be enriched at read time with one fresh provider price per
  symbol. If refresh fails or returns no evidence, the trade remains present with
  nullable price-derived values. Journal statistics exclude unpriced trades from
  return aggregates and expose `null` when no priced trade supports the result.
- Open-trade enrichment uses `PriceRefreshService.lookupFreshLatest` once per symbol
  per request and maps its origin through `PriceStatus.from`. `FRESH`: recompute,
  `priceStatus=OK`, `priceAsOf` = candle time. `STORED_*`: recompute from the stored
  price, `STALE`, `priceAsOf` = candle time. No price but a persisted `currentPrice`:
  persisted `currentPrice`, `marketValue`, `pnl`, `returnPct` unchanged, `STALE`,
  `priceAsOf` = the row's `updatedAt` converted with the JVM default zone (the same
  zone Hibernate writes it in; approximate, the last row write rather than the price
  time). No price at all: `FAILED` or `EMPTY`, `priceAsOf` null. Closed trades keep
  both fields null. Nothing is persisted for the status (no column); create/update
  keep their price resolution. Journal statistics count open trades of any status.
- Watchlists persist through `WatchlistPort`; ordered normalized symbols survive
  restart through `watchlist_symbols`.
- Research snapshot requests default to `limit=25`, cap at `limit=50`, require
  non-negative offset, and may filter comma-separated viewport symbols.
- Partial research keeps successful sections and exposes per-section evidence
  status rather than turning the whole row into invented or misleading data.

### Smart report section status

`SectionStatusMapper` (pure domain service) maps data-service availability to
`WatchlistResearchStatus`: `available`→`OK`, `insufficient`→`INSUFFICIENT_DATA`,
`unavailable`→`EMPTY`, `unparseable`→`FAILED`; any other status→`null`, never `OK`. The
reason code passes through unchanged. Overall is `OK` only when every component is `OK`,
else the most severe of `FAILED` > `INSUFFICIENT_DATA` > `EMPTY`; components with an
unrecognised status cannot make it `OK`. A component the data-service calls
`available` but whose score is null is reported with status `null` (R-7), never `OK`. No availability at all means `sectionStatus` is
`null`. When the composite is missing and the Finnhub-derived score is used, every
component and the overall are `INSUFFICIENT_DATA` with reason `fallback_source_used`.
This slice produces no `STALE`, `RATE_LIMITED` or `PENDING_REFRESH`. The Redis
`smartReportCache` value serializer reads `SmartReport` through its Lombok builder
(mixins in `RedisConfig`), so entries written before `sectionStatus` load with `null`.

### Technical, valuation, and research metrics

- Technical analysis requires at least 30 candles. Fewer candles produce an
  explicit 422 response through the route layer.
- Indicators with longer lookbacks remain nullable until sufficient history
  exists; `sma200` is not fabricated from a shorter series.
- Quantitative calculations are deterministic for identical inputs and belong
  in domain/data-service analytics, not controllers or LLM prompts.
- PEG is a current nullable valuation metric. `ValuationService` reads provider
  `pegRatio`, scores it only when present, and leaves PEG `null` when evidence is
  missing. PEG complements rather than replaces earnings quality, leverage, cash
  flow, risk, and other growth evidence.
- When every valuation ratio is absent, the aggregate valuation grade is
  `Unavailable` (`ValuationGrade.UNAVAILABLE`), never `Fair`. `ValuationMetrics`
  defaults to `Unavailable`, and the composite score reports the valuation
  component as `insufficient` (`valuation_grade_unavailable`) with a `null`
  score. Decision: `docs/product/decisions/2026-10-28-valuation-unavailable-grade.md`.
- AI summaries interpret prepared metrics. Deterministic values remain the
  authoritative evidence and are not overwritten by narrative output.

### Multi-year financial history

- `FinancialHistoryService` derives ratios in `BigDecimal` from annual statement values at
  fiscal-year end (year-end basis, no averaging). Ratios use scale 6, `HALF_UP`. A fiscal year is
  labelled by the calendar year of its fiscal-year end, except that an end falling on January 1-7 belongs to
  the previous fiscal year (52/53-week convention); points ascend by fiscal-year end and the UI identifies them by
  `fiscalYearEnd`.
- Formulas: `freeCashFlow = operatingCashFlow - capitalExpenditure`; `netDebt = totalDebt - cash`;
  `debtToEquity = totalDebt / totalEquity`; `currentRatio = currentAssets / currentLiabilities`;
  `roe = netIncome / totalEquity`; `roa = netIncome / totalAssets`; `netMargin = netIncome / revenue`;
  `fcfMargin = freeCashFlow / revenue`; `revenueGrowth = (revenue - prevRevenue) / prevRevenue`;
  `netIncomeGrowth = (netIncome - prevNetIncome) / prevNetIncome`.
- Units: `debtToEquity` and `currentRatio` are plain ratios (1.5 = 1.5x); `roe`, `roa`, `netMargin`,
  `fcfMargin`, `revenueGrowth` and `netIncomeGrowth` are fractions (0.25 = 25 %).
- Missing versus not meaningful: a null input yields a null result that is not listed in
  `notMeaningful`. A non-positive denominator (equity, liabilities, assets, revenue, or previous
  growth base) yields null and lists the ratio field name in `notMeaningful`. Growth is null
  (and not listed) when the previous point is not exactly `fiscalYear - 1`.

## Persistence Ownership

### Flyway-managed schema

Applied migrations are immutable.

| Migration | Owned schema |
|---|---|
| `V1__initial_schema.sql` | `assets`, `price_history`, `financial_statements` and their uniqueness constraints |
| `V2__agent_analysis_history.sql` | `agent_analysis_history` and ticker/time index |
| `V2_1__create_agent_analysis_history.sql` | Deliberate no-op retained to avoid a historical Flyway version collision |
| `V2_2__create_journal_trade_schema.sql` | Idempotent pre-V3 journal schema repair, applied out of order where needed |
| `V3__portfolio_transaction_ledger.sql` | `portfolios`, `portfolio_transactions`, ledger indexes, and journal link columns |
| `V4__symbol_mapping_and_asset_metadata.sql` | Asset metadata columns, `symbol_mapping`, indexes, and the DRAM manual override |
| `V5__complete_persistence_schema.sql` | `fundamental_snapshots`, `portfolio_positions`, `journal_trades`, `journal_trade_tags`, `watchlists`, `watchlist_symbols`, `opportunity_notifications`, and later `financial_statements` columns |
| `V6__allow_unknown_journal_market_values.sql` | Allows journal current/derived market values to remain `NULL` when current price evidence is unavailable |
| `V7__relabel_unresolved_asset_types.sql` | Relabels `assets` rows stored as `STOCK` with `UNAVAILABLE` metadata as `UNRESOLVED` (OQ-5) |
| `V8__manual_transaction_origin_locator.sql` | Adds `portfolio_transactions.origin_locator`, backfills `manual:legacy:<id>`, adds the manual-locator check and `(source, origin_locator)` uniqueness |
| `V9__research_evidence_snapshots.sql` | `research_evidence_snapshots` (with the captured instrument identity) and `research_evidence_fields`: append-only evidence versions with linear revision uniqueness, a value-xor-missing-reason check, and observation-time checks; no route reads them yet |
| `V10__void_portfolio_transactions.sql` | Adds nullable `portfolio_transactions.voided_at`; inverse is dropping the column |
| `V11__portfolio_states.sql` | `portfolio_states`, `portfolio_state_events`, `portfolio_state_valuations`: append-only Portfolio States with unique `(portfolio_id, version)`; the event table has no foreign key to transactions; inverse is dropping the three tables |
| `V12__portfolio_csv_imports.sql` | `portfolio_csv_imports` and `portfolio_csv_import_rows`: CSV import staging with parsed values as columns; both cascade with the portfolio; inverse is dropping the two tables |
| `V13__portfolio_pin.sql` | Adds `portfolios.pinned BOOLEAN NOT NULL DEFAULT FALSE`; read and written through `PortfolioPinPort`; inverse is dropping the column |

`price_history` is the canonical singular table name used by both migration and
entity mapping.

### Schema ownership

Flyway owns schema creation and upgrades; JPA runs with
`spring.jpa.hibernate.ddl-auto=validate`, so a startup fails when an entity and
the migrated schema disagree. Databases created earlier by Hibernate are
baselined at version 4 (`FLYWAY_BASELINE_ON_MIGRATE`) and brought forward by
`V5`, whose statements are idempotent. New schema changes require a new Flyway
migration plus matching entity, adapter, and repository tests; never edit an
applied migration.

## Entity Relationships

| Relationship | Current implementation | Delete/cascade semantics |
|---|---|---|
| Asset to price history | `price_history.asset_id` is a logical symbol reference; `PriceEntity` has no JPA `@ManyToOne` | Do not assume cascade. Asset deletion needs an explicit price-row policy. |
| Watchlist to symbols | Eager ordered `@ElementCollection` in `watchlist_symbols` | Symbols are owned values and are replaced/removed with the watchlist collection. |
| Journal trade to tags | Eager ordered `@ElementCollection` in `journal_trade_tags` | Tags are owned values removed with the trade. |
| Portfolio to transactions | `portfolio_transactions.portfolio_id` foreign key | Database `ON DELETE CASCADE`; application rejects portfolio deletion while active holdings exist. |
| Portfolio position to asset | Position stores a symbol without a required JPA asset association | Do not assume asset cascade. |
| Symbol mapping to asset | Mapping uses canonical/provider/provider-symbol fields, not an asset foreign key | Mapping lifecycle is adapter-controlled; uniqueness is per canonical/provider/provider-symbol tuple. |
| Analysis history to ticker | Append-style rows use a logical ticker and JSON payload | No automatic asset cascade or retention policy is implemented. |

## Data-Type Rules

- Monetary and financial arithmetic in the backend uses `BigDecimal`, not binary
  floating point.
- Database precision and scale declared by entities/migrations must be preserved
  when adding fields.
- Timestamps crossing service boundaries use ISO-8601; market/provider timestamps
  are normalized before domain construction.
- Symbols are normalized consistently at write/orchestration boundaries.
- Empty, null, insufficient, partial, stale, and unavailable are distinct data
  states. Consumers must not collapse them into zero unless the domain model
  explicitly defines zero as the value.

## Data Derivation Boundaries

- Portfolio holdings are derived from ordered transactions, not maintained as a
  second mutable source of truth.
- Portfolio summary/performance uses persisted positions or ledger holdings plus
  refreshed real prices. Missing history yields empty points or nullable returns.
- Journal statistics derive from persisted trades. Open trades may be enriched
  with a latest real price at read time; closed trades are not silently rewritten.
- Watchlist research aggregates independently degradable price, technical,
  fundamental, earnings, and institutional sections.
- Agent-analysis history stores successful output for audit; a result whose
  decision status is `FAILED` has no decision and is not recorded. Redis is an
  acceleration layer, not the durable history source.

## Evidence Anchors

- `backend/src/main/java/com/ozkaslibasar/financeproject/domain/model/`
- `backend/src/main/java/com/ozkaslibasar/financeproject/domain/service/PortfolioLedgerService.java`
- `backend/src/main/java/com/ozkaslibasar/financeproject/domain/service/PriceRefreshService.java`
- `backend/src/main/java/com/ozkaslibasar/financeproject/domain/service/WatchlistResearchSnapshotUseCase.java`
- `backend/src/main/java/com/ozkaslibasar/financeproject/adapter/outbound/persistence/entity/`
- `backend/src/main/resources/db/migration/`
- `data-service/app/services/technical_analysis_service.py`
- `data-service/app/services/valuation_service.py`
