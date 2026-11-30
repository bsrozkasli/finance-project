# Decision: repair the frontend CI failures left by UI redesign v2

**Recorded:** 2026-11-30

**Decision input:** Delegated to the implementing agent. The product owner delegated engineering decisions to the implementing agent (see the 2026-10-22 decision record). PR #91 (UI redesign v2) merged with failing frontend checks and `main` stayed red; the task was to repair them at the root cause without weakening the guards.

**Scope:** `frontend/` only: the unit tests `App.routes.test.tsx` and `PortfolioManagerView.test.tsx`, the mocked Playwright smoke `e2e/smoke.spec.ts`, `index.html`, `src/main.tsx`, `src/index.css`, the shared stub table `src/test/redesignRoutes.ts`, and `package.json` / `package-lock.json`.
**State:** Closed. The integrated E2E is verified statically only (decision 10).

## Findings (root causes)

1. **Unit test `/news/AAPL` (CI only).** `App.routes.test.tsx` registered `GET /news/:symbol` with `server.use`, which takes priority over the default redesign stubs. `/news/portfolio-impact` and `/news/sector-impact` therefore answered `[]`, and `PortfolioImpactPanel` threw on `query.data.items.map`. The crash only surfaces when the response lands before the test finishes; a fast machine asserts first and unmounts, a slower CI runner with coverage does not. Reproduced locally by waiting 1.5 s after render: `/news` and `/news/AAPL` failed with the exact CI error, and pass after the fix.
2. **Unit test `PortfolioManagerView`.** The lazy-panel `Suspense` fallback is also `role="status"`, so `findByRole('status')` finds two elements while that chunk loads.
3. **Mocked E2E smoke, all projects.** Three independent causes, in this order of impact. (a) `index.html` loaded Google Fonts, which the boundary guard in `e2e/fixtures.ts` aborts and then fails on at teardown, for every test. (b) The smoke mock answered every unknown GET with `[]`; the redesign endpoints and `/assets/{symbol}/detail` need objects, so the dashboard, the company header and the watchlist panels threw and the app error boundary replaced the page. (c) Four assertions or interactions were written for the pre-redesign layout (decisions 6 to 9). Failing tests retried twice at 30 s each, which is why the step ran past the 120 s wrapper (exit 124).
4. **Integrated E2E.** Same Google Fonts request as 3a, caught by the same guard.

## Decisions

1. **Fix the unit stubs, not the components.** The `/news/:symbol` stub now falls through (resolver returns `undefined`) for `items`, `portfolio-impact`, `sector-impact` and `topics`, the way Spring resolves a literal path before a path variable. The component trusts its typed contract (`src/api/redesign` has no runtime parsing by design), so a defensive `items ?? []` would hide a contract violation instead of the test defect. `ResearchWorkspace.test.tsx` has the same stub shape but renders no redesign news panel, so it is unchanged.
   - Cost if wrong: a future test that adds another `/news/<literal>` redesign route to a view must extend the list. The failure is loud (an unhandled render error).
   - Reversal: delete the list and the fall-through.
2. **`PortfolioManagerView` finds the notice by its text, then asserts `role="status"`.** The notice is the thing under test, the second status region is correct component behavior (an a11y live region while the panels load), and the semantic assertion is kept.
   - Cost if wrong: none beyond this one test.
   - Reversal: restore `findByRole('status')` once the fallback is no longer a status region.
3. **Self-host the font with `@fontsource/plus-jakarta-sans` (static, `^5.3.0`), weights 400 to 800 imported in `main.tsx`.** The boundary guard is not relaxed: it is the control that stops the app calling non-Spring origins, and a third-party font request also discloses each visitor's IP. The combined `{weight}.css` files are used because only they carry a `unicode-range` per subset; the per-subset files have none, so importing `latin` and `latin-ext` separately would let the last one override the other and break Basic Latin. Turkish glyphs (İ ı Ş ş Ğ ğ) resolve to `latin-ext`. The static package keeps the family name `Plus Jakarta Sans`, so no CSS token changes (the variable package renames it to `... Variable`). Checked in a real browser: 8 faces load (400, 500, 700, 800, latin and latin-ext), all from `127.0.0.1:5173`, zero external requests.
   - Cost if wrong: `dist/` carries every subset file the combined CSS names (cyrillic-ext and vietnamese included, woff2 plus woff fallback), about 1.5 MiB `dist` total. Browsers fetch only the subsets a page needs. Unused weights are not requested at runtime.
   - Reversal: drop the five imports and dependency; switch to `@fontsource-variable/plus-jakarta-sans` and rename the family in `index.css` if file count matters.
4. **Bundle budget unchanged.** The font is CSS and asset files; JS is 867.6 KiB raw (limit 880) and 271.6 KiB gzip (limit 275). The budget would only have been raised if the font had required it.
   - Cost if wrong: headroom is 12.4 KiB raw and 3.4 KiB gzip; the next feature may need the next raise.
   - Reversal: not applicable.
5. **The sidebar scrolls: `.desk-sidebar{overflow-y:auto}` (production CSS).** The redesign sidebar (four groups, nine links, tools block) is taller than 720 px and was exactly `100dvh` with no overflow handling, so `Ayarlar`, `Varlıkları yönet` and `Kaynak kodu` were clipped and could not be reached at 1280x720. This is a real defect, not a stale test, so the component CSS is fixed. The mobile bottom bar sets `overflow:visible` so its layout is unchanged.
   - Cost if wrong: a scrollbar can show inside the sidebar on short screens. No effect at heights where everything fits.
   - Reversal: remove the declaration; the smoke test at 1280x720 then fails again.
6. **Smoke mocks serve redesign endpoints with the unit suite's UNAVAILABLE bodies, and `/assets/{symbol}/detail` with EMPTY sections.** The route table moved from `redesignHandlers.ts` to a pure module `src/test/redesignRoutes.ts` (no msw, no Vite env) that both Vitest and Playwright import. This keeps one source for the stub shapes and invents no figure: the data sources are not approved, so UNAVAILABLE is the truthful state. The generic `[]` fallback stays for the legacy endpoints that return arrays.
   - Cost if wrong: the smoke exercises the unavailable states of the new panels, not their populated states. Populated states stay covered by the unit suite with the `fixture*` payloads.
   - Reversal: revert the table move and the two mock branches.
7. **Assertion changed: page background `rgb(14, 18, 24)` to `rgb(14, 16, 21)`.** Redesign v2 replaced the page token `#0E1218` with `#0E1015` (spec X-10, `docs/spec/proposed/ui-redesign-v2.md`). The test still checks that the desk renders on the dark token; only the expected token changed.
   - Cost if wrong: a future token change fails this test again, by design.
   - Reversal: revert the value.
8. **Assertion changed: docked source panel is checked at 1536 px, not 1440 px.** Design decision D05 docks the 280 px panel only when the viewport is at least 1440 px and at least 900 px of content remains. The redesign sidebar is 224 px (it was 184 px), so at 1440 px the content is 872 px and the modal is the correct result; at 1536 px both conditions hold. The component logic is unchanged. The 1280 px fallback to the modal, the Escape focus return and the 900 px content assertion are kept as they were.
   - Cost if wrong: the 1440 px case is no longer asserted to dock. It is not supposed to.
   - Reversal: revert the width if the sidebar returns to 184 px.
9. **Interaction changed: the search typeahead is dismissed with Escape before opening settings.** On a 375 px viewport the top bar wraps and the open result list covers the `Ayarlar` button, so the tap selects a result instead. The test asserts the MSFT result appears and then disappears after Escape; no assertion was removed. The overlap itself is normal typeahead behavior and was not changed.
   - Cost if wrong: if the overlay should not cover the button, the test no longer shows it. A dedicated layout fix would then be a separate change.
   - Reversal: remove the Escape step.
10. **Integrated E2E not run locally.** Its global setup truncates and reseeds the database behind the container named `finance_postgres`, which is the running local development database on this machine, and the backend start exceeds the 120 s command limit. The Google Fonts failure is removed and proven absent by grep of `index.html`, `src`, `public` and the built `dist`, by a browser check of the dev server (no non-localhost request), and by the mocked smoke, which runs behind the identical guard. The spec's selectors (`Sembol ekle`, `AAPL, MSFT...`, `Portföy oluştur`, `Portföyü sil`, the create placeholder) were checked to still exist in the UI. Whether the CI job passes end to end is only known from CI.
    - Cost if wrong: an integrated step that I could not execute may still fail for a reason that is not the font.
    - Reversal: not applicable.
