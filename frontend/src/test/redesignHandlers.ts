import { http, HttpResponse, type HttpHandler } from 'msw';
import { API_BASE_URL } from '../api/config';
import * as fx from './redesignFixtures';
import { GET_ROUTES } from './redesignRoutes';

const url = (path: string) => `${API_BASE_URL}${path}`;

/** Write endpoints fixtures (POST/PUT body is ignored by the stub). */
const WRITE_ROUTES: { method: 'post' | 'put'; path: string; status: number; fixture: unknown }[] = [
  { method: 'put', path: '/portfolios/:portfolioId/pin', status: 200, fixture: fx.fixturePinState },
  { method: 'put', path: '/portfolios/:portfolioId/positions/:symbol/stop-levels', status: 200, fixture: fx.fixtureStopLevel },
  { method: 'put', path: '/portfolios/:portfolioId/target-weights', status: 200, fixture: fx.fixtureTargetWeights },
  { method: 'post', path: '/transactions/parse', status: 200, fixture: fx.fixtureParsedTransactions },
  { method: 'post', path: '/transactions/bulk', status: 201, fixture: fx.fixtureBulkResult },
  { method: 'post', path: '/transactions/imports', status: 201, fixture: fx.fixtureImportPreview },
  { method: 'post', path: '/transactions/imports/:importId/commit', status: 200, fixture: fx.fixtureBulkResult },
  { method: 'post', path: '/transactions/imports/:importId/undo', status: 200, fixture: fx.fixtureUndoResult },
  { method: 'post', path: '/report-runs', status: 201, fixture: fx.fixtureReportRun },
  { method: 'post', path: '/report-schedules', status: 201, fixture: fx.fixtureReportSchedule },
];

const notImplemented = (path: string) => HttpResponse.json(
  { timestamp: fx.FIXTURE_AS_OF, status: 501, error: 'Not Implemented', message: 'Test stub: uç nokta hazır değil', path },
  { status: 501 },
);

/** Default handlers: every new GET answers 200 UNAVAILABLE; writes and file downloads answer 501. */
export const redesignDefaultHandlers = (): HttpHandler[] => [
  ...GET_ROUTES.map((route) => http.get(url(route.path), () => HttpResponse.json(route.unavailable as Record<string, unknown>))),
  http.get(url('/transactions/import-template'), ({ request }) => notImplemented(new URL(request.url).pathname)),
  http.get(url('/report-runs/:runId/download'), ({ request }) => notImplemented(new URL(request.url).pathname)),
  ...WRITE_ROUTES.map((route) => http[route.method](url(route.path), ({ request }) => notImplemented(new URL(request.url).pathname))),
  http.delete(url('/portfolios/:portfolioId/positions/:symbol/stop-levels'), ({ request }) => notImplemented(new URL(request.url).pathname)),
  http.post(url('/report-runs/:runId/email'), ({ request }) => notImplemented(new URL(request.url).pathname)),
  http.delete(url('/report-schedules/:scheduleId'), ({ request }) => notImplemented(new URL(request.url).pathname)),
  http.put(url('/watchlists/:watchlistId'), ({ request }) => notImplemented(new URL(request.url).pathname)),
];

/**
 * Test-only: handlers that answer with valid `fixture*` payloads. Use with `server.use(...)` in view
 * tests that need data; the default handlers above keep every other panel UNAVAILABLE.
 */
export const redesignFixtureHandlers = (): HttpHandler[] => [
  ...GET_ROUTES.map((route) => http.get(url(route.path), () => HttpResponse.json(route.fixture as Record<string, unknown>))),
  http.get(url('/transactions/import-template'), () => new HttpResponse('date,side,symbol,quantity,price\n', { headers: { 'Content-Type': 'text/csv' } })),
  ...WRITE_ROUTES.map((route) => http[route.method](url(route.path), () => HttpResponse.json(route.fixture as Record<string, unknown>, { status: route.status }))),
  http.delete(url('/portfolios/:portfolioId/positions/:symbol/stop-levels'), () => new HttpResponse(null, { status: 204 })),
  http.post(url('/report-runs/:runId/email'), () => new HttpResponse(null, { status: 202 })),
  http.delete(url('/report-schedules/:scheduleId'), () => new HttpResponse(null, { status: 204 })),
  http.put(url('/watchlists/:watchlistId'), () => new HttpResponse(null, { status: 200 })),
];

/** Fixture lookup for contract tests: route path -> valid payload. */
export const fixtureByPath = (path: string): unknown => GET_ROUTES.find((route) => route.path === path)?.fixture;
export const redesignGetPaths = (): string[] => GET_ROUTES.map((route) => route.path);
export const redesignUnavailableBody = (path: string): unknown => GET_ROUTES.find((route) => route.path === path)?.unavailable;
