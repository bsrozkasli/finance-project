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
calculator and ledger are registered in `DomainConfig`. Snapshot loading (daily closes
and asset metadata) lives in `PortfolioSnapshotReader`, shared with the S2 risk use
case (see "Risk, stops, target weights and rebalance"). Wire shapes are in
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

### Risk, stops, target weights and rebalance (redesign S2, 2026-11-30)

`PortfolioRiskService` loads inputs through ports (`PortfolioPort`, `PortfolioPinPort`,
`StopLevelPort`, `TargetWeightPort`, `MarketCalendarPort`) and
`PortfolioSnapshotReader`; `PortfolioRiskCalculator` holds the pure rules (no ports and
no clock: today's date and the request instant are parameters). The reader,
calculator and service are registered in `DomainConfig`. A broken stop-level or
target-weight rule raises the framework-free `PortfolioRuleViolationException`, which
`GlobalExceptionHandler` maps to `422`. Wire shapes are in `contracts.md`; the
choices the requirements left open are in
`docs/product/decisions/2026-11-30-redesign-s2-risk-stops.md`.

- **Shared valuation path.** `PortfolioSnapshotReader` holds the snapshot loading that
  S1 kept inside `PortfolioAnalyticsService`: the ledger holdings
  (`calculateHoldings`), a per-request series loader (one
  `PriceRefreshService.getFreshHistory(symbol, "1d", "3mo")` fetch per distinct symbol;
  a thrown exception is an empty series) and the asset-metadata lookup for names and
  sectors. S1 and S2 both value holdings through it, so the S1 allocation, the S2
  alerts and the rebalance weights agree. The extraction changed no S1 behavior.
  `GET /stop-levels/upcoming` and the overview share one loader across portfolios.
- **Tables (`V14`).** Rows are read and written through `StopLevelPort`
  (`StopLevelRepositoryAdapter`: upsert by `INSERT ... ON CONFLICT`, idempotent delete,
  one query for many portfolios) and `TargetWeightPort` (`TargetWeightRepositoryAdapter`:
  `replace` is a delete then insert in one transaction, so a rejected row keeps the
  old set). Both use `JdbcTemplate`. Symbols and keys are stored trimmed and
  upper-cased. A row is not deleted when its position closes.

| Table | Columns | Constraints |
|---|---|---|
| `portfolio_stop_levels` | `portfolio_id BIGINT`, `symbol VARCHAR(32)`, `stop_loss NUMERIC(19,6)` and `take_profit NUMERIC(19,6)` (both nullable), `updated_at TIMESTAMP` (default now) | primary key `(portfolio_id, symbol)`; foreign key to `portfolios(id)` `ON DELETE CASCADE`; each level `> 0` when set; at least one level set |
| `portfolio_target_weights` | `portfolio_id BIGINT`, `target_key VARCHAR(32)`, `weight NUMERIC(9,6)`, `updated_at TIMESTAMP` (default now) | primary key `(portfolio_id, target_key)`; foreign key to `portfolios(id)` `ON DELETE CASCADE`; `weight` between 0 and 1 |

- **Stop price.** The newest close of the holding's own daily series (the series S1
  values it with). It is an instrument price, so a holding in a currency other than
  the portfolio base still gets a price and a distance; the response adds
  `<SYMBOL>: levels are in <CCY>`. An empty series, or a newest close that is not
  positive, gives `price` and `distance` `null` and status `NA`.
- **Stop distance.** `STOP_LOSS`: `d = (price - level) / price`. `TAKE_PROFIT`:
  `d = (level - price) / price`. Rounded to 6 decimals; positive means room left. The
  bucket is decided on the rounded `d`:

| `d` | Status |
|---|---|
| `d <= 0` | `BREACHED` |
| `0 < d < 0.03` | `AT_RISK` |
| `0.03 <= d < 0.07` | `NEAR` |
| `d >= 0.07` | `SAFE` |
| no price | `NA` |

- **Open positions only.** A stored row whose symbol is not an open holding
  (`ledger.calculateHoldings`) yields no item and the note
  `<SYMBOL>: position closed; stored levels ignored`. One item is produced per stored
  level. The list status is `EMPTY` with no item, `AVAILABLE` when every item has a
  price, `PARTIAL` when some do, `UNAVAILABLE` when none does.
- **Stop writes.** The symbol is trimmed and upper-cased. `PUT` replaces both levels (a
  `null` or absent field clears that level) and checks in order: at least one level
  (`at least one level is required`), each level positive after rounding to 6 decimals
  (`levels must be positive`), then an open position for the symbol
  (`no open position for <SYMBOL>`). It values the whole portfolio to do so, upserts
  the row and answers with the item computed from it: the `STOP_LOSS` item when a stop
  loss is set, otherwise the `TAKE_PROFIT` item. `DELETE` removes the row, succeeds when
  none exists and does not check that the symbol is held.
- **Upcoming stops.** `pinned=true` keeps the pinned portfolios (`PortfolioPinPort`);
  `pinned=false` keeps every portfolio of the user. Items of all matching portfolios are
  ordered together and then cut to `limit`; the status and notes are computed over the
  uncut set. `currency` is the common base currency, or `null` when the portfolios use
  different ones (note `portfolios use different base currencies`) or none match.
- **Risk rule set.** Inputs are the S1 snapshot, the stored stop levels, the sector per
  symbol (`PortfolioSnapshotReader.assetInfo`, the source of the S1 sector allocation)
  and the earnings dates. Take-profit levels never raise an alert. With no open holding
  the result is `EMPTY` and no rule runs.

| Code | Severity | Raised when |
|---|---|---|
| `STOP_BREACHED` | `CRITICAL` | a `STOP_LOSS` item has status `BREACHED` |
| `STOP_AT_RISK` | `WARNING` | a `STOP_LOSS` item has status `AT_RISK` |
| `HOLDING_CONCENTRATION` | `WARNING` | a holding's weight in the S1 `HOLDING` allocation is `> 0.25` |
| `SECTOR_CONCENTRATION` | `WARNING` | a sector's weight in the S1 `SECTOR` allocation is `> 0.45`; never for `UNCLASSIFIED` |
| `DEEP_LOSS` | `WARNING` | a priced holding's `pnlPct` is `< -0.20` |
| `UPCOMING_EARNINGS` | `INFO` | an earnings date falls in `[today, today + 7 days]` (UTC dates from the clock) |

- **Skipped rules.** A rule without evidence is reported in `skipped[]` (`symbol`,
  `rule`, `reason`), never passed:

| Rule | `symbol` | `reason` | Added when |
|---|---|---|---|
| `HIGH_BETA` | `null` | `no benchmark series has an approved source (UI2-Q8)` | always while a holding is open; the beta proxy in `RiskMetricsCalculator` has no benchmark and is not used |
| `LOW_CASH`, `IDLE_CASH` | `null` | `cash is not modelled by the ledger` | always while a holding is open (one entry each) |
| `STOP_BREACHED` | the symbol | `no price` | the holding's `STOP_LOSS` item has status `NA` |
| `DEEP_LOSS` | the symbol | `no price` | the holding is unpriced under the S1 rule (no price history, or a currency other than the base) |
| `DEEP_LOSS` | the symbol | `no cost basis` | the holding is priced but its `pnlPct` is `null` (zero cost basis) |
| `HOLDING_CONCENTRATION`, `SECTOR_CONCENTRATION` | `null` | `portfolio not fully priced` | the snapshot `value` is `null` |
| `SECTOR_CONCENTRATION` | the symbol | `no sector` | the snapshot is fully priced and the holding has no sector |
| `UPCOMING_EARNINGS` | `null` | `earnings calendar unavailable` | the earnings fetch failed |

- **Alert status and policy.** With open holdings the status is the snapshot status,
  lowered from `AVAILABLE` to `PARTIAL` when the earnings fetch failed. The permanent
  gaps (`HIGH_BETA`, `LOW_CASH`, `IDLE_CASH`) do not lower it. `riskScore` and
  `riskLevel` are `null` while UI2-Q6 is open. `policyVersion` is
  `s2-default-2026-11-30`.
- **Earnings fetch.** `PortfolioRiskService` asks `MarketCalendarPort.fetchEarningsResult`
  for the distinct open symbols, sorted; nothing is asked when no holding is open. An
  `OK` outcome supplies the events, `EMPTY` means nothing is due, and every other
  outcome (`FAILED`, `RATE_LIMITED`, `INSUFFICIENT_DATA`), a `null` answer or a thrown
  `RuntimeException` counts as a failed fetch: the rule is skipped and never read as
  "no earnings". The port's default `fetchEarningsResult` wraps `fetchEarnings`, so it
  can only report `OK` or `EMPTY`; `DataServiceMarketCalendarAdapter` overrides it (see
  `operations.md`). Events of symbols that are not open, or with a missing or non-ISO
  date, are ignored; symbols match case-insensitively. One alert is raised per symbol,
  for its earliest date in the window.
- **Default targets.** With no stored row, each open holding (sorted by symbol) gets
  `0.95 / n` rounded to 6 decimals (`HALF_UP`) and `CASH` gets `0.05`; the rounded
  weights are not forced to sum to 1. With no open holding there are no targets and the
  status is `EMPTY`. Stored rows are returned as they are, ordered by key with `CASH`
  last.
- **Target validation (`PUT`).** The checks run in this order, each over the whole
  list, and the first failure answers `422` with its message:
  1. no targets: `targets must not be empty`;
  2. a key that is blank after trimming, longer than 32 characters or a `null` entry:
     `invalid key`;
  3. a repeated key after trimming and upper-casing: `duplicate key <KEY>`;
  4. a weight that is `null`, below 0 or above 1: `weight out of range for <KEY>`;
  5. the weights, rounded to 6 decimals, do not sum to 1 within 0.0001 (inclusive):
     `weights must sum to 1`.

  Keys that are not held are allowed. Weights are stored at 6 decimals.
- **Rebalance math.** Without a cash model, current weights are fractions of the
  holdings value (`snapshot.value`). The targets are the stored rows, else the default
  policy. Let `S` be the sum of the non-cash targets. Each non-cash target is
  renormalized over the invested part, `t' = t / S` (6 decimals; every `t'` is 0 when
  `S = 0`; a held symbol without a target has `t' = 0`). The `CASH` key keeps its stored
  `target` and has no `current`, `gap` or `direction`. Rows are the non-cash target keys
  and the open symbols, plus `CASH` when a cash target exists. For each non-cash row:
  - `current = value_i / snapshot.value` (6 decimals; 0 for a key that is not held);
  - `gapPp = (t' - current) x 100` (4 decimals, `HALF_UP`), from the rounded `t'` and
    `current`;
  - `direction` is `NONE` when `|gapPp| <= thresholdPp`, otherwise `INCREASE` for a
    positive gap and `REDUCE` for a negative one;
  - `notionalToClose = (t' - current) x snapshot.value` (4 decimals), set only for
    `INCREASE` and `REDUCE`, otherwise `null`.

  Open holdings with `snapshot.value` `null` or not positive are not measurable: every
  non-cash row has `null` `current`, `gapPp`, `direction` and `notionalToClose`. With
  stored targets and no open holding every `current` is 0, `gapPp` is the renormalized
  target in percentage points, `direction` follows the threshold and `notionalToClose`
  is `null`.
  Order: `|gapPp|` descending (`null` last), then key, with `CASH` last. No quantity is
  computed and no order is created (X-8).
- **Overview critical risk count.** `PortfolioAnalyticsService.overview` reads the stop
  levels of every matching portfolio with one `StopLevelPort.findByPortfolioIds` call
  and counts, per portfolio, `STOP_LOSS` items with status `BREACHED` on the snapshots
  it already loads (`PortfolioRiskCalculator.stopLossCounts`); no earnings call is made.
  A portfolio with at least one breached stop loss counts once. `STOP_LOSS` items with
  status `NA` are counted separately for the note in `contracts.md`.

### Comparison, correlation, risk-return, heatmap and benchmarks (redesign S3, 2026-11-30)

`ComparisonService` loads inputs through ports (`PortfolioPort`, `PortfolioTransactionPort`)
and `PortfolioSnapshotReader`; `ComparisonCalculator` holds the pure statistics (no ports
and no clock: the anchor and the request instant are parameters). The daily return series
comes from `PortfolioAnalyticsCalculator.dailyReturns` (`PortfolioReturnSeries`, beside
`monthlyReturns`). The calculator and the service are registered in `DomainConfig`; the
risk-free rates come from `ComparisonProperties` (see `operations.md`). Nothing is
persisted and there is no migration. Wire shapes are in `contracts.md`; the choices the
requirements left open are in `docs/product/decisions/2026-11-30-redesign-s3-comparison.md`.

- **Entities.** Every distinct ref of a request is resolved once, in request order, before
  any price is loaded. `PORTFOLIO:<id>` is a portfolio of the default user (an unknown id
  is not-found). `ALL` is the default user's portfolios sorted by id, valued as one
  combined book: their active transactions are concatenated in portfolio id order and the
  time-weighted return is computed on that one ledger in the common base currency. With
  different base currencies `ALL` is not computed (`UNAVAILABLE`, S1 note
  `portfolios use different base currencies; no FX conversion`, X-5). Nor is it computed
  when one symbol is recorded in more than one currency: every `BUY`, `SELL` and
  `DIVIDEND` with a symbol of every portfolio is read, symbol and currency compared
  upper-cased, and `ALL` is then `UNAVAILABLE`, loads no price and has one note per symbol,
  symbols in alphabetical order,
  `<SYMBOL>: recorded in several currencies (<CCY1>, <CCY2>[, ...]); no FX conversion`
  (currencies upper-cased, sorted, without duplicates; the symbol spelt as its first
  transaction has it). With no portfolio `ALL` is `EMPTY` and has no currency. A portfolio
  or `ALL` whose active transactions hold no
  `BUY` is `EMPTY` and keeps its base currency. `BENCHMARK:<CODE>` has no series (UI2-Q8):
  `UNAVAILABLE`. A computed entity none of whose bought symbols has any close is
  `UNAVAILABLE` with its unpriced notes (ref-prefixed), also when another entity sets the
  anchor. An entity that is not computed contributes no value and no anchor.
- **Prices.** One `PortfolioSnapshotReader` loader serves the whole request: one
  `PriceRefreshService.getFreshHistory(symbol, "1d", range)` fetch per symbol, shared by
  every ref that holds it (for example `ALL` and one of its portfolios), and a thrown
  exception is an empty series. `range` is the smallest of `3mo`, `6mo`, `1y`, `2y`, `5y`
  covering `m + 1` months, where `m` is the longest look-back of the request: the period
  in months for metrics and risk-return (`1M` `3mo`, `3M` `6mo`, `6M` `1y`, `1Y` `2y`),
  12 for the correlation matrix (`2y`), and for the heatmap the largest of 1 (`1D`, `1W`,
  `1M`), 3, 6 and 12 (`1Y`, `YTD`). The currency of a symbol is that of its first
  trade-like transaction (the S1 rule, shared through
  `PortfolioAnalyticsService.transactionSeries`). Within one portfolio entity that is
  unchanged; `ALL` never relies on it for a symbol with several currencies (see
  "Entities").
- **Anchor.** One date per request: the newest close date among the symbols ever bought
  by the computed entities of the request, across all of them. A trade date never moves
  it, so a trade after the last close (for example one dated on a weekend) leaves it
  unchanged. With no close at all every entity that would be computed is `UNAVAILABLE`,
  no value depends on the anchor, and the UTC date of the request stands in. A computed
  entity whose own newest close (among the symbols it ever bought) is before the anchor
  keeps its values and gets the note
  `<ref>: prices end on <yyyy-MM-dd>, before the anchor <yyyy-MM-dd>`; its status does not
  change and an entity that is not computed never gets it.
- **Windows.** A window holds the daily returns dated after its start, up to and
  including the anchor. Metrics and risk-return accept the periods `1M`, `3M`, `6M` and
  `1Y`; the correlation matrix uses `1Y`; the heatmap takes any of the windows below.
  Starts are calendar offsets from the anchor:

| Window | Start |
|---|---|
| `1D` | anchor minus 1 day |
| `1W` | anchor minus 7 days |
| `1M`, `3M`, `6M` | anchor minus 1, 3 or 6 calendar months |
| `1Y` | anchor minus 1 year |
| `YTD` | 31 December of the year before the anchor's year |

- **Daily return series.** `PortfolioReturnSeries.dailyReturns(base, transactions, series,
  from, now)` uses the valuation dates, the flow timing (inflows at the start of the day,
  outflows at the end), the base-currency flows and the formula of the S1 sleeve
  time-weighted return, and `monthlyReturns` is unchanged. It returns one entry per
  valuation date after `from` on which something was held that day or on the previous
  valuation date. A date with nothing held then or before has no entry, so a position
  that is sold in full and bought again later leaves its flat days without entries and
  the chained return skips them as cash at zero return. An entry is `null` (undefined)
  when `V(d)` or `V(d-1)` is `null` or the base `V(d-1) + I` is not positive. Trade dates
  after the newest close are not valuation dates. The series also carries `heldEver`, the
  first `BUY` trade date (`firstHeldDate`, whatever `from` is), the observation time
  (`asOf`: the newest last observation of its base-currency priced symbols, `null` when it
  has none, never the request time) and the unpriced notes (`<SYMBOL>: no price history`,
  `<SYMBOL>: currency <CCY> differs from base <BASE>; no FX conversion`,
  `<SYMBOL>: no close on or before <yyyy-MM-dd>`) of the entries it returned; the
  "non-positive base" note of the monthly series is not part of it.
- **Evidence in a window.** For an entity and a window, `n` is the number of defined
  returns and `u` the number of undefined entries (`null`) inside it.
  - Coverage: the window is covered when `firstHeldDate` is on or before its start.
  - The chained values `periodReturn` and `maxDrawdown` (and so `sharpe`, and a heatmap
    value) need a covered window with `u = 0` and at least one entry; otherwise they are
    `null`. Chain-linking across a gap would invent the missing day.
  - The distribution values `volatility`, `bestDay`, `worstDay` and `positiveDayRatio`
    need `n >= 20` and use the defined returns only, covered or not.
  - A correlation needs 20 common days on which both entities have a defined return;
    coverage does not apply to it.
- **Formulas.** Computed in `double` and rounded once to the wire scale (6 for fractions,
  4 for Sharpe and correlation), `HALF_UP`.
  - `periodReturn = prod(1 + r) - 1` over the window.
  - `volatility` = sample standard deviation (n - 1) of the defined returns x sqrt(252);
    exactly 0 when every return is equal.
  - `annualisedReturn = (1 + periodReturn)^(365 / D) - 1`, with `D` the calendar days from
    the window start to the anchor (not `n`: a day on which nothing was held has no
    entry); `sharpe = (annualisedReturn - riskFree) / volatility`, `null` without a
    `periodReturn`, a positive `volatility` or a configured rate, when `D` is not
    positive, and when the result is not finite.
  - `maxDrawdown` = the most negative `W_t / peak_t - 1` on the wealth path `W_0 = 1`,
    `W_t = W_(t-1) x (1 + r_t)`, so it is `<= 0`.
  - `bestDay` and `worstDay` = maximum and minimum defined return; `positiveDayRatio` =
    defined returns above 0 / `n`.
  - Correlation = Pearson on the common days, clamped to `[-1, 1]`; `null` when either
    series is constant on those days (zero variance), also for the matrix diagonal (see
    "Correlation matrix" in `contracts.md`).
  - `beta` is `null` for every entity: it needs a BIST 100 series, which has no approved
    source (UI2-Q8).
- **Risk-free rate.** `riskFree` is the annual rate configured for the response currency
  (the common base currency of the entities, `null` when they differ or none has one). It
  is never defaulted; `RiskMetricsCalculator`'s fixed daily rate is not used.
- **Better side.** Decided on the rounded wire values: `A` when A is higher, `B` when B is
  higher (lower volatility is better), `NONE` on a tie or a `null`; `beta` is `NONE`.
- **Status rules** are in `contracts.md`. Permanent gaps (`beta`, and `sharpe` while no
  rate applies) do not lower an entity's status.
- **Benchmarks.** `ComparisonService.benchmarks()` answers `UNAVAILABLE` with no items and
  the request time. Its use-case result carries the note
  `no benchmark has an approved data source (UI2-Q8)` and a `null` currency; the wire
  body does not.
- **Known limits.** An entity that has no entries inside a covered window gets `null` for
  it (for example `1D`) with no note. An entity whose prices end before the shared anchor
  keeps its values and carries the prices-end note (see "Anchor"), but a longer window of
  it chains only the days it has, up to its own last date, and is not marked as shorter.
  See the decision record.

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
| `V14__portfolio_stop_levels_and_target_weights.sql` | `portfolio_stop_levels` (one row per portfolio and symbol, nullable `stop_loss` and `take_profit`, each positive, at least one set) and `portfolio_target_weights` (one row per portfolio and key, `weight` in `[0, 1]`); both cascade with the portfolio; read and written through `StopLevelPort` and `TargetWeightPort`; inverse is dropping the two tables |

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
