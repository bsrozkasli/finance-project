# Decision: empty provider responses do not count toward the blacklist

**Recorded:** 2026-11-30

**Decision input:** Requested by the product owner ("1. maddeyi düzelterek başla") after a local test review surfaced the `AMBIGUOUS_BEHAVIOR` xfail. The rule details below were delegated to the implementing agent.

**Scope:** `MarketDataResolver._record_empty` (data-service) and its tests in `tests/test_market_data_resolver_fallback.py`.
**State:** Closed.

## Disposition

1. **Empties do not count.** An empty response no longer increments the per-provider failure count that `_record_failure` compares with `_FAILURE_THRESHOLD` (3). Before this change, two empty responses followed by one error blacklisted the provider for 60 seconds, which contradicted the method's own docstring ("do not blacklist").
2. **Empties do not reset either.** An empty response leaves an existing error count unchanged. Some providers (notably Yahoo) return empty data while throttled, so treating an empty as a recovery signal could hide a failing provider. Only a successful non-empty response or a healthy recovery probe resets the count, as before.
3. **Metrics unchanged.** Empty responses still increment the empty and fallback counters and `market_provider_empty_total`.
4. **Health reporting.** `consecutive_failures` in provider health now counts errors only. An empty response still does not change the provider's health status.
5. **Compatibility.** No endpoint path, DTO field or metric name changes.

## Cost if wrong

A provider that only ever returns empty data is never blacklisted and keeps being tried first, costing one wasted upstream call per request before fallback. Reverting is one line in `_record_empty` plus the two tests.
