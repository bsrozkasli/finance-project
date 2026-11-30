# Decision: redesign S2 stops, risk alerts, target weights and rebalance

**Recorded:** 2026-11-30

**Decision input:** Delegated to the implementing agent. The product owner delegated engineering decisions to the implementing agent (see the 2026-10-22 and 2026-10-29 decision records) and on 2026-11-30 approved slice S2 as the next work item. `docs/spec/proposed/ui-redesign-v2.md` §3.7 fixes the rule set, stop buckets and rebalance threshold; the choices below are the ones it left open. OQ-1 and OQ-2 are outside this delegation. Nothing here approves a provider, a data licence or the UI2-Q6 risk score.

**Scope:** The seven `Risk and stops` routes, the migration `V14__portfolio_stop_levels_and_target_weights.sql`, the extraction of `PortfolioSnapshotReader` from the S1 service, and `aggregate.criticalRiskCount` in the S1 overview. Plan: `docs/superpowers/plans/2026-11-30-redesign-s2-risk-stops-backend.md`.

**State:** Implemented on `feat/redesign-s2-risk-stops`; documented in `docs/spec/current-system/contracts.md`, `domain-and-data.md` and `operations.md`.

## Decisions

1. **Distances are signed, so "breached" can be measured.**
   - Decision: `STOP_LOSS` uses `(price − level) / price` and `TAKE_PROFIT` uses `(level − price) / price`. Positive means room left.
   - Why: the spec writes `|price − level| / price` but then defines `BREACHED` as `d ≤ 0`, which an absolute value can never reach.
   - Cost if wrong: one formula.
2. **A stop compares instrument prices with no FX.** A holding in a currency other than the base still gets a distance. The response adds the note `<SYMBOL>: levels are in <CCY>`.
   - Why: the level and the close are both in the instrument's currency.
   - Cost if wrong: one condition.
3. **One item per stored level.** A position with both a stop loss and a take profit yields two items.
   - Why: the `StopLevel` schema has a single `type`, and the frontend keys rows by symbol plus type.
4. **PUT replaces both fields.** A `null` or absent field clears that level, and the response is the stop-loss item if set, otherwise the take-profit item.
   - Why: the contract returns one `StopLevel`.
   - Cost if wrong: a client that sends one field loses the other.
5. **Levels need an open position.**
   - PUT on a symbol that is not held returns 422.
   - Stored rows for positions closed later are hidden with a note. They are not deleted, so a re-opened position finds its levels again.
6. **DELETE is idempotent.** It returns 204 even when nothing was stored.
7. **Rule violations are 422, carried by a framework-free `PortfolioRuleViolationException`.**
   - The existing handler maps `IllegalArgumentException` to 400. The contract lists 422 for these PUTs, so the new exception gets its own handler.
   - Parameter range errors stay 400.
8. **Take-profit levels never raise an alert.**
   - Why: the rule set speaks of stop breaches for long positions, meaning losses.
   - Cost if wrong: one more rule.
9. **Rules without evidence are reported in `skipped`, and they do not lower the status.**
   - `HIGH_BETA` is always skipped: there is no benchmark series with an approved source (UI2-Q8). The beta "proxy" in `RiskMetricsCalculator` has no benchmark and would be a synthetic value.
   - `LOW_CASH` and `IDLE_CASH` are always skipped because the ledger has no cash model.
   - These are permanent gaps, so they do not turn every response into `PARTIAL`. Price gaps and a failed earnings fetch do lower the status.
   - Cost if wrong: a status label.
10. **The `UNCLASSIFIED` sector bucket never raises a sector-concentration alert.** Holdings without a sector are listed in `skipped`.
    - Why: an unknown group is not a sector.
11. **`riskScore` and `riskLevel` stay `null`, and so does the overview `riskLevel` filter.**
    - Why: UI2-Q6 (the proposed formula and thresholds) is still waiting for the owner. The note now names UI2-Q6 instead of "slice S2".
12. **`criticalRiskCount` counts portfolios with a breached stop loss.**
    - Why: this is the only CRITICAL rule. The spec allows the "Kritik riskli" chip before UI2-Q6 closes.
    - It is computed from one stop-level query and the prices the overview already loads; no earnings call is made.
    - A note counts the stop levels that could not be evaluated.
13. **Default targets: equal weight across open holdings, plus 5 % `CASH`.**
    - Each holding gets `round6(0.95 / n)`. The rounded sum can differ from 1 by at most `n × 0.0000005`, which is inside the 0.0001 PUT tolerance.
14. **Rebalance measures holdings within the invested part.**
    - Without a cash model, current weights are fractions of the holdings value. Non-cash targets are renormalized to sum to 1. The `CASH` row shows its target with null current, gap and direction.
    - Why: comparing raw targets that include 5 % cash against weights that include no cash would show every holding over target.
    - Cost if wrong: the rebalance target column differs from the edited targets by the cash share. A note says so.
    - Reversal: drop the renormalization once cash is modelled.
15. **`notionalToClose` is signed and set only for `INCREASE` and `REDUCE`.** It is `(target − current) × invested value`, with no quantity and no order (X-8).
16. **Target keys need not be held.** A target for a symbol not yet bought shows `INCREASE` from 0 %.
17. **S1 snapshot loading moves into `PortfolioSnapshotReader` with no behavior change.**
    - Why: S2 must value holdings exactly as S1 does. A second copy would drift.
    - The S1 tests must stay green without assertion changes.
18. **S2 is based on `chore/ci-testcontainers` (PR #94).**
    - Why: S2 adds a migration, and without #94, CI would skip every migration and adapter test.
19. **Alert titles and messages are Turkish.** The frontend prints `title` and `message` verbatim, and X-9 makes UI copy Turkish. Enum codes stay English.

20. **An earnings calendar outage is now visible to risk alerts.**
    - The problem: `DataServiceMarketCalendarAdapter.fetchEarnings` caught every exception and returned an empty list, so an outage looked like "no earnings". AGENTS.md requires provider failure to be explicit.
    - The fix:
      - `MarketCalendarPort` has a new default method, `fetchEarningsResult`, returning `ProviderFetch`. This is the same pattern as `ResearchDataPort`.
      - The adapter overrides it and classifies exceptions with `DataServiceOutcomes.fromException`.
      - Risk alerts treat any outcome other than OK or EMPTY as a failed fetch.
    - `fetchEarnings` and `GET /calendar/earnings` are unchanged.
    - Cost if wrong: one adapter method.

### Implementation rulings (2026-11-30)

These are choices the implementing subagents made where the plan was silent. They were reviewed by the coordinating agent.

21. **Stop status uses the rounded distance.** The bucket is decided on the scale-6 rounded distance, so the displayed distance and status always agree.
    - A newest close that is not positive gives `NA`.
    - `price` and `level` are returned unrounded.
22. **A foreign-currency holding still gets stop alerts.** S1 leaves it unpriced, so its `DEEP_LOSS` is skipped with `no price`, but its stop distance is evaluated (decision 2).
    - The `STOP_BREACHED` skip entry appears only when the stop item is `NA`.
    - A priced holding with zero cost basis skips `DEEP_LOSS` with the reason `no cost basis`.
23. **Ordering and tie-breaks.**
    - Alerts: severity, code, symbol (nulls last), `observed` descending, message.
    - Skipped entries: rule, symbol (nulls last), reason.
    - Stop items: `portfolioId` is the final tie-break.
24. **Earnings.**
    - One `UPCOMING_EARNINGS` alert per symbol, using the earliest date in the window.
    - Symbols match case-insensitively. Events for symbols not held are ignored.
    - Dates are parsed strictly as ISO.
    - The port is not called when nothing is held.
25. **Validation order and rounding.**
    - Stop levels are rounded to scale 6. A level that rounds to 0 or less gives `levels must be positive`.
    - Stop checks run in this order: at least one level, then positive, then open position.
    - Target checks each run over the whole list, in the message order of the plan. The sum is checked on scale-6 weights with a tolerance of 0.0001, inclusive.
    - On PUTs, 404 is checked before 422.
    - On `upcoming` and `rebalance`, parameter errors (400) are checked before any load.
26. **Body edge cases.**
    - A PUT target-weights body without `targets` returns 400 `targets is required`, the same as S1's pin PUT.
    - An empty array returns 422.
    - A stop-levels body `{}` returns 422 `at least one level is required`.
27. **Rebalance arithmetic uses the rounded values.** `gapPp` and `notionalToClose` are computed from the scale-6 `t'` and `current`, so the displayed numbers add up.
    - Direction uses the scale-4 `gapPp`.
    - A holdings value of 0 counts as not measurable.
28. **Stored targets need no prices.** `targetWeights` with stored rows, and `putTargetWeights`, make no price fetch. The default policy and rebalance load the full snapshot.
29. **`criticalRiskCount` at the edges.**
    - It is 0 when there are no portfolios.
    - It is omitted (null) when the overview answers `UNAVAILABLE` because of a market or `riskLevel` filter, since no portfolio was evaluated.
30. **The stop PUT response is built from the validated row** rather than a re-read.
31. **`upcoming` edge cases.** `pinned=false` returns every portfolio. When no portfolio matches, the answer is `EMPTY` with `currency null` and no note.
32. **Rebalance notes.**
    - The response echoes `thresholdPp`.
    - In the `EMPTY` case the notes are only the snapshot notes.
    - Otherwise, the rebalance cash note replaces the snapshot cash note.
    - With stored targets and nothing held, `direction` follows the threshold and `notionalToClose` is null.
33. **Risk-alert notes are unfiltered.** They carry the snapshot notes, including the cash note, and then the UI2-Q6 note. `riskScore` is an integer on the wire.
34. **Unused actions.** `AlertAction` also has `ADD_NOTE` and `NONE`, as in the proposed contract. Neither is emitted.
35. **Known gap.** When the data-service answers `200 []` because it lacks a key or its upstream failed, the result reads as `EMPTY`, not as a failure. Making that visible needs a data-service contract change.

### Known costs and follow-ups

- **A stop PUT loads the whole portfolio snapshot.** That fetches prices for every holding, only to check that the position is open. Narrowing it needs a reader change.
- **`upcoming` values every matching portfolio,** including those without stored stops, because the currency set needs them.
- **A real ticker named `CASH` would collide with the cash target key.**
- **The default-target note is added even when the result is `EMPTY`.**

## Cost if wrong

- Each item is confined to the risk calculator, the use case, a constant or a message string, plus their tests.
- The wire fields already exist in the proposed contract, so reversing a decision changes no endpoint or DTO.
- The schema changes are two additive tables (`V14`). Removing them needs a new migration.
