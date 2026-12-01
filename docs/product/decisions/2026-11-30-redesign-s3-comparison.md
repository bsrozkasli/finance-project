# Decision: redesign S3 comparison metrics, correlation, risk-return, heatmap and benchmarks

**Recorded:** 2026-11-30

**Decision input:** Delegated to the implementing agent. The product owner delegated engineering decisions to the implementing agent (see the 2026-10-22 and 2026-10-29 decision records) and on 2026-11-30 approved slice S3 as the next work item. `docs/spec/proposed/ui-redesign-v2.md` §3.1, §3.2 and X-6 fix the metric definitions; the choices below are the ones they left open. OQ-1 and OQ-2 are outside this delegation. Nothing here approves a provider, a data licence or a benchmark source (UI2-Q8).

**Scope:** The five `Comparison` routes (`GET /benchmarks`, `/returns/heatmap`, `/comparison/metrics`, `/comparison/correlation-matrix`, `/comparison/risk-return`), a daily return series added beside the S1 monthly returns, and the optional risk-free rate configuration. Plan: `docs/superpowers/plans/2026-11-30-redesign-s3-comparison-backend.md`. No migration: S3 persists nothing.

**State:** Implemented on `feat/redesign-s3-comparison`; documented in `docs/spec/current-system/contracts.md`, `domain-and-data.md` and `operations.md`.

## Decisions

1. **Benchmarks stay unavailable.**
   - `GET /benchmarks` answers `UNAVAILABLE` with `items []` and a note naming UI2-Q8.
   - A `BENCHMARK:<CODE>` ref is accepted when its code is well formed, but every value for it is `null` and its entity status is `UNAVAILABLE`.
   - Why: the 2026-11-30 S2 record (decision 9) already found that no benchmark series has an approved source. The existing `/portfolio/performance/comparison` fetches benchmark aliases, but that predates the redesign and does not approve a source. Licensing a benchmark is OQ-2, outside this delegation.
   - Reversal: once a source is approved, list it in `/benchmarks` and feed its daily closes in as one more return series. The calculator already treats every entity the same way.
2. **Beta is always `null`.** It is defined against BIST 100, which has no approved series (same reason). A permanent gap like this one does not lower the status (as in S2 decision 9).
3. **"Toplam portföy" (`ALL`) is one combined ledger.**
   - The transactions of every portfolio are concatenated and valued as one book, and the time-weighted return is computed on that.
   - When the portfolios use different base currencies, `ALL` is `UNAVAILABLE` with the existing S1 note `portfolios use different base currencies; no FX conversion` (X-5). It is also `UNAVAILABLE` when one symbol is recorded in several currencies (ruling 28).
   - Why: the ledger accumulates by symbol only, and each portfolio's prefix quantities are non-negative, so the combined book can never oversell. Combined TWR is the return of the user's whole book.
4. **One anchor date per request.**
   - Every window ends on the newest close date across all symbols held by all portfolio entities in the request.
   - Window starts are calendar offsets from the anchor: `1D` −1 day, `1W` −7 days, `1M`/`3M`/`6M` −1/3/6 months, `1Y` −1 year. `YTD` starts on 31 December of the previous year.
   - A window includes the daily returns dated after its start, up to and including the anchor.
   - Why: X-6 anchors windows to the last available trading date. A shared anchor keeps A and B on the same days.
5. **Daily returns reuse the S1 time-weighted method.**
   - A new `dailyReturns` method sits beside `monthlyReturns`. It uses the same valuation dates (close dates plus trade dates), the same flow timing (inflows at the start of the day, outflows at the end) and the same "undefined on a non-positive base" rule.
   - `monthlyReturns` is not touched. The S1 tests stay unchanged.
   - Cost if wrong: a trade on a non-trading day adds one extra daily observation. It changes volatility only marginally.
6. **Coverage rule.** Only the chained values (`periodReturn`, `maxDrawdown`, `sharpe` and the heatmap cell) need the entity to have held something on or before the window start. Otherwise they are `null` with the note `<ref>: history shorter than <window>`. The distribution metrics (`volatility`, `bestDay`, `worstDay`, `positiveDayRatio`) need no coverage: they use the defined days inside the window (decision 8).
   - Why: a TWR that starts mid-window is a since-inception return labelled as a window return. The heatmap contract already says "a window without enough history is null". A day-level statistic of the days that exist is not mislabelled.
7. **Undefined days null the chained values.**
   - Some daily returns in a window can be undefined, for example an unpriced holding or a non-positive base. When that happens, `periodReturn`, `maxDrawdown` and `sharpe` (and the heatmap cell) are `null`.
   - The distribution metrics still use the defined days.
   - Why: chain-linking across a gap invents the missing day's return.
8. **Minimum sample: 20 daily returns.** `volatility`, `bestDay`, `worstDay`, `positiveDayRatio` and every correlation need at least 20 defined daily returns, or 20 common days for a correlation. Otherwise they are `null` with a note.
   - Why: about one trading month. Fewer points give unstable dispersion and correlation.
9. **Formulas.**
   - Volatility is the sample standard deviation (n − 1) of the daily returns, times √252.
   - Annualised return is `(1 + periodReturn)^(365 / D) − 1`, where D is the number of calendar days from the window start to the anchor (amended by ruling 29; it was `252 / n`, n being the number of daily returns in the window).
   - Sharpe is `(annualised return − riskFreeRate) / volatility`.
   - Max drawdown is the most negative `W_t / peak_t − 1` on the wealth path `W_0 = 1`, `W_t = W_{t−1} × (1 + r_t)`. It is reported as a value ≤ 0.
   - Correlation is Pearson on the days where both series have a return. It is `null` when either series has zero variance.
10. **The risk-free rate is configured per currency, and has no default.**
    - Properties: `comparison.risk-free.<CCY>.rate` (an annual decimal) and `comparison.risk-free.<CCY>.source`. They are unset by default, so Sharpe is `null` with a note.
    - The response's `riskFreeRate` and `riskFreeSource` are those of the response currency. When the entities have no common currency, both are `null` and Sharpe is `null`.
    - Why: one rate cannot serve TRY and USD portfolios, and a hard-coded rate would be a synthetic value. `RiskMetricsCalculator`'s fixed daily rate is not reused for the same reason.
    - A missing rate is a configuration gap, so it does not lower the status.
11. **"Better side" is decided server-side, for every metric key.**
    - Higher is better for `periodReturn`, `sharpe`, `maxDrawdown` (closer to 0), `bestDay`, `worstDay` and `positiveDayRatio`. Lower is better for `volatility`. `beta` is always `NONE`.
    - A tie at the wire scale, or a `null` on either side, gives `NONE`.
12. **Wire scales.** Fractions (returns, volatility, drawdown, day stats, ratio) use scale 6, `HALF_UP`, as in S1. `sharpe` and correlations use scale 4. The statistics are computed in `double` and rounded once at the end.
13. **Ref grammar and limits.**
    - A ref is one of `ALL`, `PORTFOLIO:<id>` (id ≥ 1) or `BENCHMARK:<CODE>` (`[A-Z0-9]{1,16}`, upper-cased before matching).
    - Anything else is 400 `invalid ref <value>`. An unknown portfolio is 404.
    - `refs` lists hold 1 to 10 entries, or 400.
    - Duplicate refs are allowed and answered in order. The compare screen can pick the same entity twice.
14. **Labels.** A portfolio's label is its name, `ALL` is `Toplam portföy`, and a benchmark's label is its code. Labels are UI copy, so they are Turkish (X-9).
15. **Status.**
    - Each entity is `EMPTY` (never held anything), `AVAILABLE` (every metric that is not a permanent gap is non-null), `UNAVAILABLE` (none is) or `PARTIAL`.
    - A response is `EMPTY` when every entity is empty, and `AVAILABLE` when every entity is available. It is `UNAVAILABLE` when no entity is available or partial, and `PARTIAL` otherwise.
    - The heatmap, correlation and risk-return statuses use the same rule over their cells.
16. **`currency`** is the common base currency of the portfolio entities. It is `null` when they differ (with a note that each return is in its own currency) or when there is no portfolio entity. `asOf` is the newest observation time among the series used (an entity with no priced observation has none, ruling 30), else the clock.
17. **History range.** Prices load through the S1 loader with `rangeCovering(months + 1)`, so a 1Y window reads two years. There is one fetch per symbol per request.

### Implementation rulings (2026-12-01)

These are choices made during implementation where the plan was silent or wrong. The coordinating agent ruled on each one, and each was checked against the code before it was recorded here.

18. **A zero-variance series has no correlation, not even with itself.**
    - The correlation-matrix diagonal is `null` for a zero-variance series even with 20 or more returns, because Pearson is undefined there. The plan said the diagonal is `1.0000` from 20 returns, and the proposed OpenAPI described it as always 1. Both are corrected.
    - An off-diagonal cell with a zero-variance side is also `null`, with no note.
19. **The heatmap undefined-day note names the window.**
    - The text is `<ref>: <k> daily return(s) undefined in the <WINDOW> window`.
    - Metrics and risk-return use the generic text `<ref>: <k> daily return(s) undefined in the window`.
20. **No "correlation needs 20 common daily returns" note for an entity that is not computed.** An entity that is forced (benchmark, mixed-currency `ALL`, a portfolio without any close) or never held adds no such note, in metrics and in the matrix.
21. **Cell-level status for the matrix, the heatmap and risk-return.**
    - A cell is `EMPTY` if an involved entity is `EMPTY`, else `AVAILABLE` when it is non-null, else `UNAVAILABLE`.
    - The response rule of decision 15 then applies over the cells.
22. **Notes from forced entities.**
    - The mixed-currency `ALL` note (`portfolios use different base currencies; no FX conversion`) and the benchmark note (`BENCHMARK:<CODE>: no benchmark series has an approved source (UI2-Q8)`) are used verbatim.
    - The no-close notes of a forced-`UNAVAILABLE` portfolio carry the ref prefix, for example `PORTFOLIO:1: AAA: no price history`.
    - A portfolio with no close for any bought symbol is forced to `UNAVAILABLE` even when another entity sets the anchor.
23. **A never-held entity is forced to `EMPTY` and keeps its currency.** It still counts toward the response `currency` and the risk-free rate lookup. `ALL` without portfolios has no currency.
24. **`GET /benchmarks` serializes only `status`, `asOf` and `items`.**
    - It has no `currency` and no `notes`, because the proposed OpenAPI and the frontend zod schema define exactly that.
    - The UI2-Q8 reason is therefore visible only as `UNAVAILABLE` plus this documentation. The use-case result still carries the note.
25. **A missing required query parameter answers the standard `400`.**
    - The message is `Required parameter '<name>' is missing`. Before, it fell through to the general handler and answered `500`.
    - No consumer relied on the `500`. The handler is global, so every route with a required query parameter gets it.
26. **`ComparisonProperties` rejects more than the plan listed.** Besides a rate outside `[-1, 1]` and a blank source, startup also fails for a missing rate and for keys that differ only in case.
27. **`PortfolioAnalyticsService.transactionSeries` was extracted as a package-private static.** S3 shares the S1 per-symbol currency choice through it. S1 behavior is unchanged: the instance method delegates to it with a new loader.
28. **`ALL` is not computed when a symbol is recorded in several currencies.**
    - After the base-currency check, `ALL` reads every `BUY`, `SELL` and `DIVIDEND` with a symbol of every portfolio. If one symbol (compared upper-cased) carries more than one currency (compared upper-cased), `ALL` is `UNAVAILABLE` and no price is loaded for it.
    - There is one note per such symbol, symbols in alphabetical order: `<SYMBOL>: recorded in several currencies (<CCY1>, <CCY2>[, ...]); no FX conversion`. The currencies are upper-cased, sorted and without duplicates, and the symbol is spelt as its first transaction has it.
    - S1's per-portfolio rule is unchanged: a portfolio still takes the currency of the first trade-like transaction of a symbol.
    - Why: a symbol takes the currency of its first trade-like transaction and `ALL` concatenates the portfolios in id order, so the answer depended on the id order, carried no note, and could price one portfolio's shares in another currency. No FX source is approved (X-5), so converting is not an option.
    - Cost if wrong: a user who records one symbol in two currencies on purpose (for example a dual listing under one ticker) loses `ALL`; the portfolio entities still work. Reversal: once an FX port exists, convert instead of refusing.
29. **Sharpe is annualised over calendar time (amends decision 9).**
    - `annualised = (1 + periodReturn)^(365 / D) − 1`, where `D` is the number of calendar days from the window start to the anchor. Sharpe is `(annualised − riskFreeRate) / volatility`, and `null` when `D` is not positive or on the existing null conditions. Volatility is unchanged: sample standard deviation times √252.
    - Why: a day with nothing held has no entry, so `n` counts only invested days. A book sold out and bought back inside the window was annualised over the shorter time, and its Sharpe was overstated.
    - Cost if wrong: only the Sharpe value moves, because of one expression in `ComparisonCalculator`. The 365-day year is a convention the requirements do not give.
30. **`asOf` does not take the request time for an entity without a priced observation.**
    - `dailyReturns` returns `asOf` `null` when no held symbol has a base-currency priced observation (also when nothing was held). The answer's `asOf` is the newest non-null entity `asOf`, else the request time. `monthlyReturns` and the composition history keep the S1 rule, which falls back to the request time.
    - Why: an entity whose symbols are all in another currency than its base still has closes, so it is computed, and its series fell back to the request time. The answer, which takes the newest value across entities, then reported the request time as an observation time.
    - Cost if wrong: only `asOf` moves, to the request time when no entity has a priced observation.
31. **An entity whose prices end before the anchor is noted, not nulled.**
    - Each computed portfolio entity whose newest close among its bought symbols is before the anchor gets the note `<ref>: prices end on <yyyy-MM-dd>, before the anchor <yyyy-MM-dd>`. Its values are kept and its status does not change. An entity that is not computed never gets it.
    - Why: a market holiday leaves a gap that does not change a window return, so nulling would discard correct values. A short window that is `null` with no explanation would look like a defect.
    - Cost if wrong: one more note on such entities. Removing the note changes nothing else.

### Known costs and follow-ups

- **Short windows can still be `null` without a note.** A portfolio that has no entries inside a covered window gets `null` for it with no explaining note. A portfolio whose prices end before the shared anchor now carries the prices-end note (ruling 31), but a longer window of it still chains only the days it has, up to its own last date.
- **The zod `Benchmark.currency` and `source` fields are optional but not nullable,** while the DTO always serializes them. This must be settled before a benchmark source is approved.

## Cost if wrong

- Each decision is confined to the comparison calculator, the use case, a constant or a note string, plus their tests.
- The wire fields already exist in the proposed contract and the frontend schemas, so reversing a decision changes no endpoint or DTO.
- Nothing is persisted.
