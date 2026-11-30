// Pure data (no msw, no Vite env): the GET route table of the redesign v2 contract, shared by the Vitest MSW
// handlers (redesignHandlers.ts) and the Playwright browser mocks (e2e/smoke.spec.ts).
import * as fx from './redesignFixtures';

/** Body every analytic endpoint returns while its data source is not approved (spec: never an estimate). */
export const unavailable = (extra: Record<string, unknown> = {}) => ({
  status: 'UNAVAILABLE',
  asOf: fx.FIXTURE_AS_OF,
  notes: ['Test stub: veri kaynağı yok'],
  ...extra,
});

export interface GetRoute {
  path: string;
  /** Valid response used by view tests (`fixture*` values only exist in tests). */
  fixture: unknown;
  /** Default response: UNAVAILABLE with the collections the schema requires left empty. */
  unavailable: unknown;
}

export const GET_ROUTES: GetRoute[] = [
  { path: '/benchmarks', fixture: fx.fixtureBenchmarks, unavailable: unavailable({ items: [] }) },
  { path: '/portfolios/overview', fixture: fx.fixturePortfolioOverview, unavailable: unavailable({ total: 0, items: [], aggregate: {} }) },
  { path: '/portfolios/:portfolioId/summary', fixture: fx.fixturePortfolioSummary, unavailable: unavailable() },
  { path: '/portfolios/:portfolioId/allocation', fixture: fx.fixtureAllocation, unavailable: unavailable({ slices: [] }) },
  { path: '/portfolios/:portfolioId/gains', fixture: fx.fixtureGains, unavailable: unavailable({ items: [] }) },
  { path: '/portfolios/:portfolioId/monthly-returns', fixture: fx.fixtureMonthlyReturns, unavailable: unavailable({ items: [] }) },
  { path: '/portfolios/:portfolioId/holdings/analysis', fixture: fx.fixtureHoldingsAnalysis, unavailable: unavailable({ items: [] }) },
  { path: '/portfolios/:portfolioId/composition-history', fixture: fx.fixtureCompositionHistory, unavailable: unavailable({ dates: [], series: [] }) },
  { path: '/returns/heatmap', fixture: fx.fixtureReturnsHeatmap, unavailable: unavailable({ windows: [], rows: [] }) },
  { path: '/portfolios/:portfolioId/stop-levels', fixture: fx.fixtureStopLevels, unavailable: unavailable({ items: [] }) },
  { path: '/stop-levels/upcoming', fixture: fx.fixtureStopLevels, unavailable: unavailable({ items: [] }) },
  { path: '/portfolios/:portfolioId/risk-alerts', fixture: fx.fixtureRiskAlerts, unavailable: unavailable({ counts: {}, items: [] }) },
  { path: '/portfolios/:portfolioId/target-weights', fixture: fx.fixtureTargetWeights, unavailable: unavailable({ targets: [] }) },
  { path: '/portfolios/:portfolioId/rebalance-suggestions', fixture: fx.fixtureRebalanceSuggestions, unavailable: unavailable({ items: [] }) },
  { path: '/comparison/metrics', fixture: fx.fixtureComparisonMetrics, unavailable: unavailable({ a: { ref: 'ALL', label: '-' }, b: { ref: 'ALL', label: '-' } }) },
  { path: '/comparison/correlation-matrix', fixture: fx.fixtureCorrelationMatrix, unavailable: unavailable({ labels: [], matrix: [] }) },
  { path: '/comparison/risk-return', fixture: fx.fixtureRiskReturn, unavailable: unavailable({ points: [] }) },
  { path: '/analytics/earnings/summary', fixture: fx.fixtureEarningsSummary, unavailable: unavailable({ items: [] }) },
  { path: '/analytics/earnings/monthly', fixture: fx.fixtureEarningsMonthly, unavailable: unavailable({ items: [] }) },
  { path: '/analytics/earnings/sources', fixture: fx.fixtureEarningsSources, unavailable: unavailable() },
  { path: '/analytics/earnings/yearly', fixture: fx.fixtureEarningsYearly, unavailable: unavailable({ items: [] }) },
  { path: '/analytics/earnings/contributors', fixture: fx.fixtureContributors, unavailable: unavailable({ items: [] }) },
  { path: '/analytics/earnings/by-portfolio', fixture: fx.fixtureEarningsByPortfolio, unavailable: unavailable({ total: 0, items: [] }) },
  { path: '/transactions/recent', fixture: fx.fixtureRecentTransactions, unavailable: unavailable({ items: [] }) },
  { path: '/journal/decisions', fixture: fx.fixtureJournalDecisions, unavailable: unavailable({ total: 0, items: [] }) },
  { path: '/calendar/events', fixture: fx.fixtureCalendarEvents, unavailable: unavailable({ items: [] }) },
  { path: '/news/items', fixture: fx.fixtureNewsItems, unavailable: unavailable({ total: 0, items: [] }) },
  { path: '/news/portfolio-impact', fixture: fx.fixturePortfolioNewsImpact, unavailable: unavailable({ items: [] }) },
  { path: '/news/sector-impact', fixture: fx.fixtureSectorImpact, unavailable: unavailable({ items: [] }) },
  { path: '/news/topics', fixture: fx.fixtureTopics, unavailable: unavailable({ items: [] }) },
  { path: '/watchlists/:watchlistId/performance', fixture: fx.fixtureWatchlistPerformance, unavailable: unavailable({ items: [] }) },
  { path: '/companies/:symbol/analysis', fixture: fx.fixtureCompanyAnalysis, unavailable: unavailable() },
  { path: '/companies/:symbol/ratio-history', fixture: fx.fixtureRatioHistory, unavailable: unavailable({ points: [] }) },
  { path: '/companies/:symbol/quarterly-trend', fixture: fx.fixtureQuarterlyTrend, unavailable: unavailable({ points: [] }) },
  { path: '/companies/:symbol/statements', fixture: fx.fixtureCompanyStatements, unavailable: unavailable({ periods: [], lines: [] }) },
  { path: '/companies/:symbol/peers', fixture: fx.fixturePeers, unavailable: unavailable({ items: [] }) },
  {
    path: '/report-templates',
    fixture: fx.fixtureReportTemplates,
    unavailable: { delivery: { email: false, pdf: false, xlsx: false }, items: [] },
  },
  { path: '/report-runs/performance', fixture: fx.fixturePerformanceReport, unavailable: unavailable() },
  { path: '/report-runs/realized-pnl', fixture: fx.fixtureRealizedPnlReport, unavailable: unavailable({ costMethod: 'AVERAGE_COST', disclaimer: '-', rows: [] }) },
  { path: '/report-runs/dividends', fixture: fx.fixtureDividendReport, unavailable: unavailable({ disclaimer: '-', rows: [] }) },
  { path: '/report-runs', fixture: fx.fixtureReportRuns, unavailable: { total: 0, items: [] } },
  { path: '/report-runs/:runId', fixture: fx.fixtureReportRun, unavailable: unavailable({ runId: 'none', templateId: 'PERFORMANCE', createdAt: fx.FIXTURE_AS_OF }) },
  { path: '/report-schedules', fixture: fx.fixtureReportSchedules, unavailable: { items: [] } },
];
