import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { API_BASE_URL } from '../../api/config';
import { server } from '../../test/server';
import CompositionPanel from './CompositionPanel';

const body = {
  status: 'PARTIAL',
  asOf: '2026-07-09T09:00:00Z',
  currency: 'TRY',
  notes: ['AAA: no price history'],
  dates: ['2026-06-01', '2026-06-08', '2026-06-15', '2026-06-22', '2026-06-29'],
  series: [
    { key: 'AAA', values: [10, 10, null, 10, 10] },
    { key: 'BBB', values: [10, 10, 10, 10, 10] },
  ],
};

const useBody = () => server.use(
  http.get(`${API_BASE_URL}/portfolios/:portfolioId/composition-history`, () => HttpResponse.json(body)),
);

const polygons = (container: HTMLElement) => Array.from(container.querySelectorAll('polygon'));

describe('CompositionPanel', () => {
  it('leaves a gap for a null value instead of drawing it as zero', async () => {
    useBody();
    const { container } = render(<CompositionPanel portfolioId={1} />);
    expect(await screen.findByText(/AAA: no price history/)).toBeInTheDocument();

    // AAA is split by the gap into two areas, BBB is one continuous area.
    expect(polygons(container)).toHaveLength(3);
  });

  it('skips dates with a missing value in weight mode without rescaling', async () => {
    useBody();
    const { container } = render(<CompositionPanel portfolioId={1} />);
    await screen.findByText(/AAA: no price history/);

    await userEvent.click(screen.getByRole('button', { name: 'Ağırlık %' }));

    const shapes = polygons(container);
    expect(shapes).toHaveLength(2);
    // 4 complete dates remain, each polygon has a top and bottom edge point per date.
    shapes.forEach((shape) => expect(shape.getAttribute('points')?.split(' ')).toHaveLength(8));
  });
});
